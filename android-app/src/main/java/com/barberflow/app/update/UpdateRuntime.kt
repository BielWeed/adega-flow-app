package com.barberflow.app.update

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.barberflow.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Coordena no processo o ciclo completo de atualizações dentro do app:
 * faxina de arquivos antigos ao abrir, checagem automática silenciosa (máx. 1 vez / 12 h),
 * consulta manual, download com progresso, conferência do APK e instalação via `PackageInstaller`.
 */
object UpdateRuntime {
    private val scopeLock = Any()
    private val confirmLock = Any()
    private var workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val startupCleanupDone = AtomicBoolean(false)
    private val downloadActive = AtomicBoolean(false)

    @Volatile
    private var activeSessionId: Int = -1

    @Volatile
    private var activeInstallUpdate: VerifiedUpdate? = null

    private var isPanelResumed: Boolean = false
    private var pendingConfirmIntent: Intent? = null
    private var pendingConfirmForResume: Boolean = false

    private val _state = MutableStateFlow(initialStateFromBuildConfig())
    val state: StateFlow<UpdateCheckState> = _state.asStateFlow()

    private val _availableBannerUpdate = MutableStateFlow<VerifiedUpdate?>(null)
    val availableBannerUpdate: StateFlow<VerifiedUpdate?> = _availableBannerUpdate.asStateFlow()

    private val refetchReasons: Set<UpdateFailureReason> = setOf(
        UpdateFailureReason.INTEGRITY_FAILED,
        UpdateFailureReason.INVALID_PACKAGE,
        UpdateFailureReason.DOWNLOAD_SECURITY,
        UpdateFailureReason.DOWNLOAD_TOO_LARGE,
    )

    init {
        UpdateInstaller.setEventListener(::handleInstallEvent)
    }

    private fun configuredOrNull(): UpdateConfiguration? {
        if (BuildConfig.UPDATE_MANIFEST_URL.isBlank() || BuildConfig.UPDATE_PUBLIC_KEY.isBlank()) {
            return null
        }
        return runCatching {
            UpdateConfiguration(BuildConfig.UPDATE_MANIFEST_URL, BuildConfig.UPDATE_PUBLIC_KEY)
        }.getOrNull()
    }

    private fun initialStateFromBuildConfig(): UpdateCheckState =
        if (configuredOrNull() == null) UpdateCheckState.NotConfigured else UpdateCheckState.Idle

    /**
     * Executa faxina (1 vez por processo) e checagem automática (máx. 1 vez / 12 h, só se configurado),
     * sempre fora da thread principal e sem propagar erro de rede.
     */
    suspend fun runStartupTasks(context: Context) {
        val appContext = context.applicationContext ?: context
        withContext(Dispatchers.IO) {
            ensureStartupCleanup(appContext)
            if (BuildConfig.UPDATE_MANIFEST_URL.isBlank() || BuildConfig.UPDATE_PUBLIC_KEY.isBlank()) {
                return@withContext
            }
            val checker = UpdateAutoChecker(
                manifestUrl = BuildConfig.UPDATE_MANIFEST_URL,
                publicKey = BuildConfig.UPDATE_PUBLIC_KEY,
                store = SharedPrefsUpdateCheckStore(appContext),
                fetcher = { config ->
                    UpdateClient(config).check(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE)
                },
            )
            val candidate = checker.checkIfDue()
            if (candidate != null) {
                _availableBannerUpdate.value = candidate
                val current = _state.value
                if (current is UpdateCheckState.Idle || current is UpdateCheckState.UpToDate) {
                    _state.value = UpdateCheckState.Available(candidate)
                }
            }
        }
    }

    fun ensureStartupCleanup(context: Context) {
        val appContext = context.applicationContext ?: context
        if (!downloadActive.get() && startupCleanupDone.compareAndSet(false, true)) {
            runCatching {
                UpdateCleanup.cleanOldUpdates(
                    updatesDir = UpdateCleanup.updatesDir(appContext),
                    installedVersionCode = BuildConfig.VERSION_CODE,
                )
            }
        }
    }

    fun checkForUpdates() {
        val activeConfig = configuredOrNull() ?: return
        val current = _state.value
        if (current is UpdateCheckState.Checking ||
            current is UpdateCheckState.Downloading ||
            current is UpdateCheckState.Verifying
        ) {
            return
        }
        launchExclusive {
            clearPendingConfirmation()
            _state.value = UpdateCheckState.Checking
            try {
                val candidate = UpdateClient(activeConfig).check(
                    packageName = BuildConfig.APPLICATION_ID,
                    currentVersion = BuildConfig.VERSION_CODE,
                )
                if (candidate == null) {
                    _availableBannerUpdate.value = null
                    _state.value = UpdateCheckState.UpToDate
                } else {
                    _availableBannerUpdate.value = candidate
                    _state.value = UpdateCheckState.Available(candidate)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.value = UpdateCheckState.Failed(classifyUpdateError(error))
            }
        }
    }

    /** Iniciado somente pelo toque explícito do barbeiro em "Atualizar agora" ou "Tentar de novo". */
    fun startUpdate(context: Context, update: VerifiedUpdate) {
        val appContext = context.applicationContext ?: context
        if (isUpdateExpired(update, System.currentTimeMillis())) {
            _availableBannerUpdate.value = null
            _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
            return
        }
        if (!UpdateInstaller.canRequestPackageInstalls(appContext)) {
            _state.value = UpdateCheckState.NeedsPermission(update)
            return
        }
        beginDownloadVerifyAndInstall(appContext, update)
    }

    fun openPermissionSettings(context: Context) {
        val current = _state.value as? UpdateCheckState.NeedsPermission ?: return
        val opened = UpdateInstaller.openUnknownSourcesSettings(context)
        if (!opened) {
            _state.value = UpdateCheckState.InstallFailed(
                reason = UpdateFailureReason.PERMISSION_SETTINGS_UNAVAILABLE,
                update = current.update,
            )
        }
    }

    /**
     * Chamado no `ON_RESUME` do `UpdatePanel`:
     * - abre uma única vez o `confirmIntent` guardado se o diálogo de instalação se perdeu em segundo plano;
     * - ou confere de novo a permissão ao voltar dos Ajustes.
     */
    fun onResumeInUpdatePanel(context: Context) {
        val confirmToLaunch = synchronized(confirmLock) {
            isPanelResumed = true
            if (_state.value is UpdateCheckState.AwaitingConfirmation &&
                pendingConfirmForResume &&
                pendingConfirmIntent != null
            ) {
                val intent = pendingConfirmIntent
                pendingConfirmIntent = null
                pendingConfirmForResume = false
                intent
            } else {
                null
            }
        }
        if (confirmToLaunch != null) {
            launchStoredConfirmation(context, confirmToLaunch)
            return
        }
        val current = _state.value as? UpdateCheckState.NeedsPermission ?: return
        val appContext = context.applicationContext ?: context
        if (UpdateInstaller.canRequestPackageInstalls(appContext)) {
            if (isUpdateExpired(current.update, System.currentTimeMillis())) {
                _availableBannerUpdate.value = null
                _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
            } else {
                beginDownloadVerifyAndInstall(appContext, current.update)
            }
        }
    }

    /** Chamado no `ON_PAUSE` / `onDispose` do `UpdatePanel` para saber quando o painel saiu de foco. */
    fun onPauseInUpdatePanel() {
        synchronized(confirmLock) {
            isPanelResumed = false
        }
    }

    fun onSecondaryAction(context: Context) {
        when (val current = _state.value) {
            is UpdateCheckState.AwaitingConfirmation -> {
                val confirmToLaunch = synchronized(confirmLock) {
                    val intent = pendingConfirmIntent
                    pendingConfirmIntent = null
                    pendingConfirmForResume = false
                    intent
                }
                if (confirmToLaunch != null) {
                    launchStoredConfirmation(context, confirmToLaunch)
                } else {
                    startUpdate(context, current.update)
                }
            }
            is UpdateCheckState.InstallFailed -> {
                if (current.reason in refetchReasons || isUpdateExpired(current.update, System.currentTimeMillis())) {
                    checkForUpdates()
                } else {
                    startUpdate(context, current.update)
                }
            }
            else -> checkForUpdates()
        }
    }

    private fun launchStoredConfirmation(context: Context, confirmIntent: Intent) {
        val failure = UpdateInstaller.launchConfirmationIntent(context, confirmIntent)
        if (failure != null) {
            val update = activeInstallUpdate
                ?: (_state.value as? UpdateCheckState.AwaitingConfirmation)?.update
            abandonActiveSession(context)
            if (update != null) {
                _state.value = UpdateCheckState.InstallFailed(failure, update)
            }
        }
    }

    private fun clearPendingConfirmation() {
        synchronized(confirmLock) {
            pendingConfirmIntent = null
            pendingConfirmForResume = false
        }
    }

    private fun abandonActiveSession(context: Context): Int {
        clearPendingConfirmation()
        val previousId = activeSessionId
        activeSessionId = -1
        if (previousId != -1) {
            UpdateInstaller.abandonSession(context, previousId)
        }
        return previousId
    }

    private fun beginDownloadVerifyAndInstall(appContext: Context, update: VerifiedUpdate) {
        if (!downloadActive.compareAndSet(false, true)) return
        launchExclusive {
            try {
                val previousSessionId = abandonActiveSession(appContext)
                val updatesDir = UpdateCleanup.updatesDir(appContext)
                val cachedApk = File(updatesDir, "${update.versionCode}.apk")
                val apkFile = if (cachedApk.isFile && verifyFileSha256(cachedApk, update.sha256)) {
                    cachedApk
                } else {
                    cachedApk.delete()
                    _state.value = UpdateCheckState.Downloading(update, bytesDownloaded = 0L, totalBytes = null)
                    var lastPublishedPercent = -1
                    var lastPublishedAtMs = 0L
                    val currentJob = coroutineContext[Job]
                    UpdateDownloader(updatesDir).download(
                        update = update,
                        onProgress = { progress ->
                            val nowMs = System.currentTimeMillis()
                            val percent = progress.totalBytes?.takeIf { it > 0L }?.let { total ->
                                ((progress.bytesDownloaded.coerceIn(0L, total) * 100L) / total).toInt()
                            }
                            val shouldEmit = when {
                                percent != null -> percent != lastPublishedPercent
                                else -> lastPublishedAtMs == 0L || (nowMs - lastPublishedAtMs) >= 200L
                            }
                            if (shouldEmit) {
                                if (percent != null) lastPublishedPercent = percent
                                lastPublishedAtMs = nowMs
                                _state.value = UpdateCheckState.Downloading(
                                    update = update,
                                    bytesDownloaded = progress.bytesDownloaded,
                                    totalBytes = progress.totalBytes,
                                )
                            }
                        },
                        isCancelled = { currentJob?.isActive == false },
                    )
                }

                _state.value = UpdateCheckState.Verifying(update)
                if (!verifyFileSha256(apkFile, update.sha256)) {
                    apkFile.delete()
                    _state.value = UpdateCheckState.InstallFailed(UpdateFailureReason.INTEGRITY_FAILED, update)
                    return@launchExclusive
                }

                val validation = UpdateApkValidator.validateAndDeleteOnFailure(
                    apkFile = apkFile,
                    expectedVersionCode = update.versionCode,
                    inspector = AndroidApkInspector(appContext),
                )
                if (validation is ApkValidationResult.Invalid) {
                    _state.value = UpdateCheckState.InstallFailed(
                        reason = classifyApkValidationFailure(validation.reason),
                        update = update,
                    )
                    return@launchExclusive
                }

                if (!UpdateInstaller.canRequestPackageInstalls(appContext)) {
                    _state.value = UpdateCheckState.NeedsPermission(update)
                    return@launchExclusive
                }

                activeInstallUpdate = update
                UpdateInstaller.install(
                    context = appContext,
                    apkFile = apkFile,
                    expectedVersionCode = update.versionCode,
                    previousSessionId = previousSessionId,
                    onSessionCreated = { sessionId ->
                        activeSessionId = sessionId
                    },
                )
                if (_state.value is UpdateCheckState.Verifying) {
                    _state.value = UpdateCheckState.AwaitingConfirmation(update)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (downloadError: UpdateDownloadException) {
                _state.value = UpdateCheckState.InstallFailed(classifyDownloadFailure(downloadError), update)
            } catch (_: Exception) {
                _state.value = UpdateCheckState.InstallFailed(UpdateFailureReason.INSTALL_FAILED, update)
            } finally {
                downloadActive.set(false)
            }
        }
    }

    private fun handleInstallEvent(event: InstallCallbackEvent) {
        val expectedSession = activeSessionId
        if (expectedSession == -1) {
            return
        }
        if (event.sessionId != -1 && event.sessionId != expectedSession) {
            return
        }
        val update = activeInstallUpdate
            ?: (_state.value as? UpdateCheckState.AwaitingConfirmation)?.update
            ?: return

        when (event) {
            is InstallCallbackEvent.PendingUserAction -> {
                synchronized(confirmLock) {
                    pendingConfirmIntent = event.confirmIntent?.let { Intent(it) }
                    pendingConfirmForResume = event.confirmIntent != null &&
                        (!isPanelResumed || !event.launchedFromReceiver)
                }
                _state.value = UpdateCheckState.AwaitingConfirmation(update)
            }
            is InstallCallbackEvent.Succeeded -> {
                clearPendingConfirmation()
                activeSessionId = -1
                activeInstallUpdate = null
                _availableBannerUpdate.value = null
                _state.value = UpdateCheckState.Installed(update)
            }
            is InstallCallbackEvent.Failed -> {
                clearPendingConfirmation()
                activeSessionId = -1
                _state.value = UpdateCheckState.InstallFailed(event.reason, update)
            }
        }
    }

    private fun launchExclusive(block: suspend () -> Unit) {
        synchronized(scopeLock) {
            activeJob?.cancel()
            activeJob = workScope.launch { block() }
        }
    }

    internal fun resetForTest() {
        synchronized(scopeLock) {
            activeJob?.cancel()
            activeJob = null
            workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
        synchronized(confirmLock) {
            isPanelResumed = false
            pendingConfirmIntent = null
            pendingConfirmForResume = false
        }
        startupCleanupDone.set(false)
        downloadActive.set(false)
        activeSessionId = -1
        activeInstallUpdate = null
        _availableBannerUpdate.value = null
        _state.value = initialStateFromBuildConfig()
        UpdateInstaller.setEventListener(::handleInstallEvent)
    }

    internal fun setAwaitingInstallForTest(update: VerifiedUpdate, sessionId: Int) {
        activeInstallUpdate = update
        activeSessionId = sessionId
        _state.value = UpdateCheckState.AwaitingConfirmation(update)
    }

    internal fun setAvailableUpdateForTest(update: VerifiedUpdate?) {
        _availableBannerUpdate.value = update
        if (update != null) {
            _state.value = UpdateCheckState.Available(update)
        }
    }
}

/**
 * Roda faxina + checagem automática (12 h, silenciosa e só se configurado) ao entrar na tela inicial
 * e expõe a versão disponível para o aviso discreto "Nova versão disponível".
 */
@Composable
internal fun rememberAvailableUpdate(): State<VerifiedUpdate?> {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        try {
            UpdateRuntime.runStartupTasks(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Checagem automática nunca trava a tela nem exibe erro de rede.
        }
    }
    val rawState = UpdateRuntime.availableBannerUpdate.collectAsState()
    return remember(rawState) {
        derivedStateOf {
            rawState.value?.takeUnless { isUpdateExpired(it, System.currentTimeMillis()) }
        }
    }
}

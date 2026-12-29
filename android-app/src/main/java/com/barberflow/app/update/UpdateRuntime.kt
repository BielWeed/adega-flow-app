package com.barberflow.app.update

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.barberflow.app.BuildConfig
import com.barberflow.app.messaging.StoppedWithoutWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.coroutines.coroutineContext

/**
 * Coordena no processo o ciclo completo de atualizações dentro do app:
 * faxina de arquivos antigos ao abrir, checagem automática silenciosa (máx. 1 vez / 1 h),
 * consulta manual, download com progresso, conferência do APK e instalação via `PackageInstaller`.
 */
object UpdateRuntime {
    private val scopeLock = Any()
    private val confirmLock = Any()
    private var workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private var startupJob: Job? = null

    private val startupCleanupDone = AtomicBoolean(false)
    private val downloadActive = AtomicBoolean(false)

    /**
     * `issuedAt` do manifesto que trouxe cada oferta que este processo já viu, por `versionCode` (caça K4a). O cache guarda UMA versão
     * só: quando a 7 o sobrescreve, o carimbo da 6, que a tela ainda mostra (esperando o diálogo do sistema), não pode se perder, senão
     * uma leitura atrasada trata a 6 como oferta sem carimbo e a retira. Só cresce para a mesma versão. Sempre sob [scopeLock].
     */
    private val offerStamps = HashMap<Int, Long>()

    @Volatile
    private var lastAppContext: Context? = null

    @Volatile
    private var activeSessionId: Int = -1

    @Volatile
    private var activeInstallUpdate: VerifiedUpdate? = null

    /** Geração monotônica da sessão de instalação ativa; sempre acessada sob [scopeLock]. */
    private var activeInstallToken: Long = 0L

    private var isPanelResumed: Boolean = false
    private var pendingConfirmIntent: Intent? = null
    private var pendingConfirmForResume: Boolean = false
    private var awaitingPermissionSettingsReturn: Boolean = false

    /** Costura de teste/distribuição: desligada na versão Play (`BuildConfig.SELF_UPDATE_ENABLED == false`). */
    @Volatile
    internal var selfUpdateEnabled: () -> Boolean = { BuildConfig.SELF_UPDATE_ENABLED }

    private val _state = MutableStateFlow(initialStateFromBuildConfig())
    val state: StateFlow<UpdateCheckState> = _state.asStateFlow()

    private val _availableBannerUpdate = MutableStateFlow<VerifiedUpdate?>(null)
    val availableBannerUpdate: StateFlow<VerifiedUpdate?> = _availableBannerUpdate.asStateFlow()

    /**
     * Falhas que não se resolvem repetindo o mesmo APK em cache ou a mesma URL do manifesto:
     * exigem apagar o APK em cache e consultar o manifesto novamente.
     */
    internal val refetchReasons: Set<UpdateFailureReason> = setOf(
        UpdateFailureReason.INTEGRITY_FAILED,
        UpdateFailureReason.INVALID_PACKAGE,
        UpdateFailureReason.DOWNLOAD_SECURITY,
        UpdateFailureReason.DOWNLOAD_TOO_LARGE,
        UpdateFailureReason.DOWNLOAD_UNAVAILABLE,
        UpdateFailureReason.INSTALL_INCOMPATIBLE,
        UpdateFailureReason.INSTALL_BLOCKED,
        UpdateFailureReason.INSTALL_FAILED,
    )

    @Volatile
    internal var configProvider: () -> UpdateConfiguration? = ::configuredOrNull

    /** Costura de teste: substitui a consulta ao canal, devolvendo só a versão nova (sem o carimbo `issuedAt` do manifesto). */
    @Volatile
    internal var manifestFetcher: ((UpdateConfiguration) -> VerifiedUpdate?)? = null

    /**
     * Costura de teste, como [manifestFetcher], mas devolve também o `issuedAt` do manifesto lido ([ManifestReading]): é o que a
     * consulta de verdade sempre tem, com ou sem versão nova. Vale antes de [manifestFetcher].
     */
    @Volatile
    internal var manifestReader: ((UpdateConfiguration) -> ManifestReading)? = null

    @Volatile
    internal var apkDownloader: (File, VerifiedUpdate, (DownloadProgress) -> Unit, () -> Boolean) -> File =
        ::defaultDownloadApk

    @Volatile
    internal var apkValidator: (Context, File, Int) -> ApkValidationResult = ::defaultValidateApk

    @Volatile
    internal var canInstallChecker: (Context) -> Boolean = UpdateInstaller::canRequestPackageInstalls

    @Volatile
    internal var permissionSettingsOpener: (Context) -> Boolean = UpdateInstaller::openUnknownSourcesSettings

    @Volatile
    internal var sessionAbandoner: (Context, Int) -> Unit = UpdateInstaller::abandonSession

    private val defaultSessionInfoChecker: (Context, Int) -> Boolean = { context, sessionId ->
        val appContext = context.applicationContext ?: context
        runCatching {
            appContext.packageManager.packageInstaller.getSessionInfo(sessionId) != null
        }.getOrDefault(true)
    }

    /** Costura de teste: verifica fora das travas se a sessão ainda existe no `PackageInstaller`. */
    @Volatile
    internal var sessionInfoChecker: (Context, Int) -> Boolean = defaultSessionInfoChecker

    @Volatile
    private var syntheticTestSessionId: Int = -1

    @Volatile
    internal var apkInstaller: (Context, File, Int, Int, (Int) -> Unit) -> Int = ::defaultInstallApk

    @Volatile
    internal var clockMillis: () -> Long = System::currentTimeMillis

    @Volatile
    internal var elapsedClock: () -> Long = SystemClock::elapsedRealtime

    @Volatile
    internal var installedVersionCodeProvider: () -> Int = { BuildConfig.VERSION_CODE }

    init {
        UpdateInstaller.setEventListener(::handleInstallEvent)
    }

    internal fun configuredOrNull(): UpdateConfiguration? {
        if (!selfUpdateEnabled()) return null
        if (BuildConfig.UPDATE_MANIFEST_URL.isBlank() || BuildConfig.UPDATE_PUBLIC_KEY.isBlank()) {
            return null
        }
        return runCatching {
            UpdateConfiguration(BuildConfig.UPDATE_MANIFEST_URL, BuildConfig.UPDATE_PUBLIC_KEY)
        }.getOrNull()
    }

    /** Uma consulta ao canal: a versão nova (se houver) e o `issuedAt` do manifesto lido. As costuras de teste, quando definidas, mandam. */
    private fun readManifest(config: UpdateConfiguration): ManifestReading {
        manifestReader?.let { return it(config) }
        manifestFetcher?.let { return ManifestReading.withoutStamp(it(config)) }
        return defaultReadManifest(config)
    }

    private fun defaultReadManifest(config: UpdateConfiguration): ManifestReading =
        UpdateClient(config).read(
            packageName = BuildConfig.APPLICATION_ID,
            currentVersion = BuildConfig.VERSION_CODE,
            now = clockMillis,
        )

    private fun defaultDownloadApk(
        updatesDir: File,
        update: VerifiedUpdate,
        onProgress: (DownloadProgress) -> Unit,
        isCancelled: () -> Boolean,
    ): File = UpdateDownloader(updatesDir).download(
        update = update,
        onProgress = onProgress,
        isCancelled = isCancelled,
    )

    private fun defaultValidateApk(
        appContext: Context,
        apkFile: File,
        expectedVersionCode: Int,
    ): ApkValidationResult = UpdateApkValidator.validateAndDeleteOnFailure(
        apkFile = apkFile,
        expectedVersionCode = expectedVersionCode,
        inspector = AndroidApkInspector(appContext),
    )

    private fun defaultInstallApk(
        appContext: Context,
        apkFile: File,
        expectedVersionCode: Int,
        previousSessionId: Int,
        onSessionCreated: (Int) -> Unit,
    ): Int = UpdateInstaller.install(
        context = appContext,
        apkFile = apkFile,
        expectedVersionCode = expectedVersionCode,
        previousSessionId = previousSessionId,
        onSessionCreated = onSessionCreated,
    )

    internal fun initialStateFromBuildConfig(): UpdateCheckState =
        if (configuredOrNull() == null) UpdateCheckState.NotConfigured else UpdateCheckState.Idle

    private fun isBusyState(state: UpdateCheckState): Boolean =
        state is UpdateCheckState.Checking ||
            state is UpdateCheckState.Preparing ||
            state is UpdateCheckState.Downloading ||
            state is UpdateCheckState.Verifying

    private fun isOperationRunningLocked(): Boolean =
        activeJob?.isActive == true || downloadActive.get() || isBusyState(_state.value)

    /**
     * Executa faxina (1 vez por processo) e checagem automática (máx. 1 vez / 1 h, só se configurado),
     * sempre em [workScope] (independente da aba atual) e sem propagar erro de rede.
     */
    suspend fun runStartupTasks(context: Context) {
        ensureStartupTasksStarted(context).join()
    }

    internal fun ensureStartupTasksStarted(context: Context): Job {
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        return synchronized(scopeLock) {
            val existing = startupJob
            if (existing != null && existing.isActive) {
                existing
            } else {
                val job = workScope.launch(start = CoroutineStart.LAZY) {
                    val self = coroutineContext[Job]
                    try {
                        executeStartupTasks(appContext)
                    } finally {
                        synchronized(scopeLock) {
                            if (startupJob === self) {
                                startupJob = null
                            }
                        }
                    }
                }
                startupJob = job
                job.start()
                job
            }
        }
    }

    private fun executeStartupTasks(appContext: Context) {
        ensureStartupCleanup(appContext)
        if (!selfUpdateEnabled()) {
            clearInheritedUpdaterIfDisabled(appContext)
            return
        }
        val activeConfig = configProvider() ?: return
        val store = SharedPrefsUpdateCheckStore(appContext)
        var fetchSucceeded = false
        // O que esta consulta leu do canal (inclusive o carimbo do manifesto quando não há versão nova).
        var reading: ManifestReading? = null
        val checker = UpdateAutoChecker(
            manifestUrl = activeConfig.manifestUrl,
            publicKey = activeConfig.publicKey,
            // A janela de 1 h conta também a consulta que o vigia acabou de fazer em segundo plano.
            store = StartupCheckTimestampStore(store, clockMillis),
            now = clockMillis,
            fetcher = { config ->
                val read = readManifest(config)
                if (!admitReading(appContext, read.issuedAt)) throw StaleManifestReadingException()
                reading = read
                fetchSucceeded = true
                read.update
            },
        )
        val candidate = checker.checkIfDue()
        if (fetchSucceeded) {
            val readingStamp = reading?.issuedAt ?: ManifestReading.UNKNOWN_ISSUED_AT
            val nowMs = clockMillis()
            val validCandidate = candidate?.takeIf {
                it.versionCode > installedVersionCodeProvider() && !isUpdateExpired(it, nowMs)
            }
            if (validCandidate != null) {
                var abandonedSession = -1
                synchronized(scopeLock) {
                    acceptReadingOfferLocked(appContext, validCandidate, readingStamp) { abandonedSession = it }
                }
                abandonSessionOutsideLock(appContext, abandonedSession)
            } else {
                // Só retira o que a leitura PROVA retirado (K3b): a abertura que leu o manifesto velho enquanto o vigia anunciava o novo
                // não apaga a oferta, o cache nem o APK dele.
                var shouldClearNotice = false
                var abandonedSession = -1
                synchronized(scopeLock) {
                    if (admitReading(appContext, readingStamp)) {
                        shouldClearNotice = true
                        abandonedSession = applyNoUpdateAvailableLocked(appContext, nowMs, readingStamp)
                        clearCachedOfferIfWithdrawn(appContext, readingStamp)
                    }
                }
                abandonSessionOutsideLock(appContext, abandonedSession)
                // A consulta deu certo e o canal não oferece versão válida: o aviso da versão retirada sai da bandeja, como no
                // vigia. Sem isto a consulta gravava `last_check`, o vigia pulava a rede e o aviso ficava até 1 h a mais.
                if (shouldClearNotice) clearWithdrawnNotice(appContext, readingStamp)
            }
        } else {
            synchronized(scopeLock) {
                if (!isOperationRunningLocked()) {
                    val current = _state.value
                    if (current is UpdateCheckState.NeedsPermission && isUpdateExpired(current.update, clockMillis())) {
                        awaitingPermissionSettingsReturn = false
                        _availableBannerUpdate.value = null
                        runCatching { store.writeCachedUpdate(null) }
                        _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    }
                }
            }
        }
    }

    /**
     * Consulta que deu certo e não achou versão válida: tira da bandeja o aviso de uma versão MAIOR que a instalada que o canal
     * já não oferece (ver [UpdateNotification.clearIfWithdrawn]). Só depois de resposta do canal: sem resposta não se sabe. [readingIssuedAt]
     * é o carimbo do manifesto que a consulta leu: leitura mais velha que o manifesto do aviso (ou sem carimbo) não limpa. Nunca lança.
     */
    private fun clearWithdrawnNotice(context: Context?, readingIssuedAt: Long) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching { UpdateNotification(target).clearIfWithdrawn(installedVersionCodeProvider(), readingIssuedAt) }
    }

    /**
     * Consulta concluída sem versão nova (ou versão retirada): tira o aviso e a oferta da tela, sem atrapalhar operação em curso.
     *
     * Toda oferta que a tela ainda mostra e o canal já não tem é RETIRADA: some da tela, do cache e do disco (o APK conferido). Isso
     * inclui `InstallFailed` por um motivo que se resolve repetindo (fora de [refetchReasons]: instalação cancelada, sem rede no
     * download, memória cheia): o botão "Tentar de novo" instalava do disco o APK retirado, sem consultar o canal (caça K2c). As falhas
     * de [refetchReasons] seguem na tela com o erro (o botão delas já consulta o canal). E inclui `AwaitingConfirmation`, com o
     * diálogo do sistema aberto: a sessão é abandonada (como em [checkForUpdates]), então o diálogo não instala mais nada e o botão da
     * tela não reabre a confirmação. Só se chega aqui com uma consulta que DEU CERTO (falha de rede nunca chama isto), e uma operação
     * em curso (baixando, conferindo) não é interrompida: ela termina e a próxima consulta decide.
     *
     * Deve ser chamado com [scopeLock] adquirido; devolve o `sessionId` para abandonar fora da trava.
     */
    private fun applyNoUpdateAvailableLocked(context: Context?, nowMs: Long, readingIssuedAt: Long): Int {
        val targetContext = context ?: lastAppContext
        var sessionToAbandon = -1
        if (!isOperationRunningLocked()) {
            val current = _state.value
            // K3b: uma leitura MAIS VELHA que o manifesto que trouxe a oferta (CDN atrasado, consulta que começou antes de o vigia
            // anunciar a versão) não prova que o canal a retirou: a oferta, o APK e a sessão do instalador ficam.
            val onScreen = offerOnScreen(current) ?: _availableBannerUpdate.value
            if (onScreen != null && !ManifestReading.provesWithdrawal(offerIssuedAtLocked(storeFor(context), onScreen), readingIssuedAt)) {
                return -1
            }
            _availableBannerUpdate.value = null
            when (current) {
                is UpdateCheckState.Available -> {
                    awaitingPermissionSettingsReturn = false
                    sessionToAbandon = detachWithdrawnActiveSessionLocked(context, targetContext, readingIssuedAt, current.update)
                    discardWithdrawnOffer(context, current.update)
                    _state.value = UpdateCheckState.UpToDate
                }
                is UpdateCheckState.NeedsPermission -> {
                    awaitingPermissionSettingsReturn = false
                    sessionToAbandon = detachWithdrawnActiveSessionLocked(context, targetContext, readingIssuedAt, current.update)
                    discardWithdrawnOffer(context, current.update)
                    _state.value = if (isUpdateExpired(current.update, nowMs)) {
                        UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    } else {
                        UpdateCheckState.UpToDate
                    }
                }
                // Falha que o "Tentar de novo" resolve repetindo o MESMO APK ou a mesma URL (fora de [refetchReasons]). As de
                // [refetchReasons] ficam na tela com o erro: o botão delas apaga o APK e consulta o canal, então não instala nada.
                is UpdateCheckState.InstallFailed -> if (current.reason !in refetchReasons) {
                    sessionToAbandon = detachWithdrawnActiveSessionLocked(context, targetContext, readingIssuedAt, current.update)
                    discardWithdrawnOffer(context, current.update)
                    _state.value = UpdateCheckState.UpToDate
                }
                is UpdateCheckState.AwaitingConfirmation -> {
                    sessionToAbandon = detachActiveSessionLocked(targetContext)
                    discardWithdrawnOffer(context, current.update)
                    _state.value = UpdateCheckState.UpToDate
                }
                else -> Unit
            }
        }
        return sessionToAbandon
    }

    /**
     * Solta a sessão ativa (ex.: reidratada após Process Death enquanto a tela voltou para `Available`)
     * quando ela pertence à oferta retirada ou quando a leitura também prova a retirada da versão dela
     * com carimbo conhecido. Nunca abandona uma sessão de outra versão sem prova. Sempre sob [scopeLock].
     */
    private fun detachWithdrawnActiveSessionLocked(
        context: Context?,
        targetContext: Context?,
        readingIssuedAt: Long,
        withdrawnOffer: VerifiedUpdate,
    ): Int {
        if (activeSessionId == -1) return -1
        val activeUpdate = activeInstallUpdate
        val matchesWithdrawn = activeUpdate != null && activeUpdate.versionCode == withdrawnOffer.versionCode
        val activeStamp = activeUpdate?.let { offerIssuedAtLocked(storeFor(context), it) }
            ?: ManifestReading.UNKNOWN_ISSUED_AT
        val provenWithdrawn = activeStamp > ManifestReading.UNKNOWN_ISSUED_AT &&
            ManifestReading.provesWithdrawal(activeStamp, readingIssuedAt)
        if (!matchesWithdrawn && !provenWithdrawn) return -1
        return detachActiveSessionLocked(targetContext)
    }

    /** A oferta que o estado da tela carrega, se carrega uma. */
    private fun offerOnScreen(state: UpdateCheckState): VerifiedUpdate? = when (state) {
        is UpdateCheckState.Available -> state.update
        is UpdateCheckState.NeedsPermission -> state.update
        is UpdateCheckState.InstallFailed -> state.update
        is UpdateCheckState.AwaitingConfirmation -> state.update
        else -> null
    }

    /** O cache de atualização de [context] (ou do último contexto conhecido); `null` se ainda não há nenhum. */
    private fun storeFor(context: Context?): SharedPrefsUpdateCheckStore? {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return null
        return runCatching { SharedPrefsUpdateCheckStore(target) }.getOrNull()
    }

    /**
     * K5: a porta de entrada de TODA leitura do canal (abertura, vigia e "Procurar atualização"). `false` = o manifesto é mais velho que
     * o mais novo que este aparelho já leu (um CDN atrasado): nada pode mudar com ele. Sem isto, uma versão RETIRADA voltava: a
     * retirada apagava a oferta com o carimbo dela, e não sobrava com o que comparar.
     *
     * Quem lê a rede chama uma vez ao receber (para a leitura velha não gastar a janela de 1 h) e quem aplica chama DE NOVO já com
     * [scopeLock]: entre as duas, outra rota pode ter lido um manifesto mais novo. Repetir não faz mal: o mesmo carimbo entra.
     */
    internal fun admitReading(context: Context?, readingIssuedAt: Long): Boolean = synchronized(scopeLock) {
        storeFor(context)?.admitManifestIssuedAt(readingIssuedAt) ?: true
    }

    /**
     * A oferta que o app tem agora: a da tela, senão a do aviso em tela, senão a do cache; a primeira que ainda vale (maior que a
     * instalada e dentro da validade). Com [scopeLock] adquirido.
     */
    private fun currentOfferLocked(store: SharedPrefsUpdateCheckStore?): VerifiedUpdate? {
        val nowMs = clockMillis()
        val installedVersion = installedVersionCodeProvider()
        return listOfNotNull(
            offerOnScreen(_state.value),
            _availableBannerUpdate.value,
            store?.let { runCatching { it.readCachedUpdate() }.getOrNull() },
        ).firstOrNull { it.versionCode > installedVersion && !isUpdateExpired(it, nowMs) }
    }

    /** A oferta guardada no cache, se ainda vale (maior que a instalada e dentro da validade). Com [scopeLock] adquirido. */
    private fun validCachedOfferLocked(store: SharedPrefsUpdateCheckStore?): VerifiedUpdate? {
        val cached = store?.let { runCatching { it.readCachedUpdate() }.getOrNull() } ?: return null
        return cached.takeIf { it.versionCode > installedVersionCodeProvider() && !isUpdateExpired(it, clockMillis()) }
    }

    /**
     * Entre a oferta da tela e a do cache, a de MAIOR carimbo (no empate, a da tela): a que fica quando uma leitura que ENTROU não prova
     * a retirada delas. Com a consulta em voo o vigia só escreve no cache, e a do cache pode ser a mais nova. Para a leitura recusada pela
     * marca d'água, ver [offerAfterStaleReadingLocked]. Com [scopeLock] adquirido.
     */
    private fun newestKnownOfferLocked(store: SharedPrefsUpdateCheckStore?): VerifiedUpdate? =
        listOfNotNull(currentOfferLocked(store), validCachedOfferLocked(store)).maxByOrNull { offerIssuedAtLocked(store, it) }

    /**
     * A consulta manual foi recusada por ser mais velha que a marca d'água: que oferta volta à tela? Só a que o manifesto mais novo já lido
     * ainda oferece. Toda leitura aceita renova o carimbo da versão que oferece ou a retira; com a consulta em voo, porém, a retirada não
     * mexe na oferta da tela nem no APK. Então oferta conhecida com carimbo ABAIXO da marca já saiu do canal: sai do cache e do disco
     * aqui, senão "Atualizar agora" a instalaria do disco, sem rede. Com [scopeLock] adquirido.
     */
    private fun offerAfterStaleReadingLocked(context: Context?): VerifiedUpdate? {
        val store = storeFor(context)
        val watermark = store?.readMaxManifestIssuedAt() ?: ManifestReading.UNKNOWN_ISSUED_AT
        val (stillOffered, withdrawn) = listOfNotNull(currentOfferLocked(store), validCachedOfferLocked(store))
            .distinctBy { it.versionCode }
            .partition { offerIssuedAtLocked(store, it) >= watermark }
        withdrawn.forEach { discardWithdrawnOffer(context, it) }
        return stillOffered.firstOrNull()
    }

    /**
     * A leitura de carimbo [readingIssuedAt] que oferece [candidate] é atrasada demais para trocar as ofertas que o app já conhece? Alguma
     * oferta conhecida (a [current], da tela ou do aviso, e a do cache) é de OUTRA versão e a leitura não prova que o canal a retirou (K4d, K4j
     * e K4l): um CDN atrasado serve um manifesto mais velho que o da oferta, e ele não a troca nem no cache. A mesma versão nunca é atrasada.
     * Com [scopeLock] adquirido.
     */
    private fun isStaleAgainstKnownOffers(
        store: SharedPrefsUpdateCheckStore?,
        candidate: VerifiedUpdate,
        readingIssuedAt: Long,
        current: VerifiedUpdate?,
    ): Boolean = listOfNotNull(current, validCachedOfferLocked(store)).distinctBy { it.versionCode }.any {
        it.versionCode != candidate.versionCode && !ManifestReading.provesWithdrawal(offerIssuedAtLocked(store, it), readingIssuedAt)
    }

    /** Guarda o carimbo da oferta [versionCode] na memória do processo. Só cresce. Com [scopeLock] adquirido. */
    private fun rememberOfferStamp(versionCode: Int, issuedAt: Long) {
        if (issuedAt <= ManifestReading.UNKNOWN_ISSUED_AT) return
        offerStamps[versionCode] = maxOf(offerStamps[versionCode] ?: ManifestReading.UNKNOWN_ISSUED_AT, issuedAt)
    }

    /**
     * `issuedAt` do manifesto que trouxe [offer]; 0 quando não se sabe. É o maior entre o que o processo lembra por versão
     * ([offerStamps]) e o que o cache guarda para ESSA versão (ou, no cache sem carimbo da 0.4.0, o do aviso da mesma versão, K4g): o
     * cache só guarda uma versão, a memória guarda a que a tela mostra (K4a). Com [scopeLock] adquirido.
     */
    private fun offerIssuedAtLocked(store: SharedPrefsUpdateCheckStore?, offer: VerifiedUpdate): Long {
        val remembered = offerStamps[offer.versionCode] ?: ManifestReading.UNKNOWN_ISSUED_AT
        val stored = store?.let { runCatching { it.readOfferIssuedAtOrNotice(offer.versionCode) }.getOrNull() } ?: ManifestReading.UNKNOWN_ISSUED_AT
        return maxOf(remembered, stored)
    }

    /**
     * Uma leitura que DEU CERTO trouxe a versão [candidate] (maior que a instalada e dentro da validade), do manifesto de carimbo
     * [readingIssuedAt]: grava a oferta no cache e, sem operação em curso, a põe na tela. Cache, carimbo e tela mudam sob [scopeLock],
     * a mesma trava da retirada (K4b). Antes de o cache ser sobrescrito, o carimbo da oferta atual vai para a memória (K4a).
     *
     * K4d: uma leitura que oferece uma versão MENOR que a oferta atual só a troca se prova que o canal a retirou (carimbo igual ou
     * maior que o da oferta, ver [ManifestReading.provesWithdrawal]): é a volta do canal para a versão anterior, que é legítima. Um CDN
     * atrasado também oferece a versão anterior, com um manifesto MAIS VELHO, e então nada muda (nem o cache). Se a troca vale, o APK
     * da versão que saiu também sai do disco.
     *
     * K4j: o simétrico. O canal voltou da 7 para a 6 e um CDN atrasado ainda serve o manifesto da 7 (mais velho que o da 6): a 7 retirada
     * não toma o lugar da 6. Vale para toda versão diferente da oferta, menor ou maior: só com carimbo igual ou maior que o da oferta.
     * Uma oferta sem carimbo conhecido não tem como ser comparada e é trocada como antes.
     *
     * K4e e K4m: se a leitura prova que a versão da sessão aberta no diálogo do sistema (AwaitingConfirmation) foi retirada, a sessão é
     * abandonada e a tela passa a oferecer a versão anterior: sem isso a dona ainda instalaria a versão retirada. Só vale para versão
     * MENOR que a da sessão (a volta do canal) e com a prova do carimbo da sessão: uma versão igual ou maior, ou uma oferta de outra
     * versão que saiu do cache, não mexe no diálogo que a dona está prestes a confirmar. Deve ser chamado com [scopeLock] adquirido.
     *
     * Devolve `false` quando a leitura foi recusada por ser atrasada (nada mudou) e `true` quando a oferta foi aceita (K4o): o vigia só
     * avisa na bandeja de uma oferta aceita.
     */
    private fun acceptReadingOfferLocked(
        appContext: Context,
        candidate: VerifiedUpdate,
        readingIssuedAt: Long,
        onSessionDetached: (Int) -> Unit = {},
    ): Boolean {
        if (!admitReading(appContext, readingIssuedAt)) return false
        val store = storeFor(appContext)
        val previousCachedCode = validCachedOfferLocked(store)?.versionCode
        val current = currentOfferLocked(store)
        val currentStamp = current?.let { offerIssuedAtLocked(store, it) } ?: ManifestReading.UNKNOWN_ISSUED_AT
        val replaced = current?.takeIf { candidate.versionCode < it.versionCode }
        // K4j e K4l: qualquer versão DIFERENTE de uma oferta conhecida (a atual e a do cache) exige a prova do carimbo dela.
        if (isStaleAgainstKnownOffers(store, candidate, readingIssuedAt, current)) return false
        val currentState = _state.value
        // K4m: a sessão do diálogo do sistema é a da versão da TELA, não a da oferta que sai do cache: só cai com versão MENOR que a dela e a
        // prova do carimbo dela. Decidido antes de o cache ser sobrescrito (o carimbo dela pode estar só nele).
        val awaitingSession = (currentState as? UpdateCheckState.AwaitingConfirmation)?.update
        val abandonAwaitingSession = awaitingSession != null && candidate.versionCode < awaitingSession.versionCode &&
            ManifestReading.provesWithdrawal(offerIssuedAtLocked(store, awaitingSession), readingIssuedAt)
        // Fora de AwaitingConfirmation (ex.: após Process Death, _state voltou para Available(v6) com activeSessionId/activeInstallUpdate
        // reidratados para v6), qualquer oferta de outra versão provada contra a sessão ativa precisa desanexá-la para que eventos
        // atrasados não sequestrem a nova oferta.
        val activeSessionUpdate = activeInstallUpdate.takeIf { activeSessionId != -1 }
        val activeSessionStamp = activeSessionUpdate?.let { offerIssuedAtLocked(store, it) } ?: ManifestReading.UNKNOWN_ISSUED_AT
        val detachActiveSession = currentState !is UpdateCheckState.AwaitingConfirmation &&
            activeSessionUpdate != null &&
            activeSessionUpdate.versionCode != candidate.versionCode &&
            (activeSessionUpdate.versionCode == current?.versionCode || activeSessionStamp > ManifestReading.UNKNOWN_ISSUED_AT) &&
            ManifestReading.provesWithdrawal(activeSessionStamp, readingIssuedAt)
        val keptAwaitingSessionVersion = awaitingSession?.takeIf { !abandonAwaitingSession }?.versionCode
        val keptActiveSessionVersion = activeSessionUpdate?.takeIf { !detachActiveSession }?.versionCode
        if (awaitingSession != null) rememberOfferStamp(awaitingSession.versionCode, offerIssuedAtLocked(store, awaitingSession))
        if (activeSessionUpdate != null) rememberOfferStamp(activeSessionUpdate.versionCode, activeSessionStamp)
        if (current != null) rememberOfferStamp(current.versionCode, currentStamp)
        validCachedOfferLocked(store)?.let { rememberOfferStamp(it.versionCode, offerIssuedAtLocked(store, it)) }
        rememberOfferStamp(candidate.versionCode, readingIssuedAt)
        runCatching { store?.writeCachedUpdate(candidate, readingIssuedAt) }
        if (isOperationRunningLocked()) return true
        // Apaga APKs órfãos de qualquer versão substituída (maior OU menor que a nova), preservando a oferta aceita e sessão/instalação ativa.
        val protectedInstallVersion = activeInstallUpdate
            ?.takeUnless { abandonAwaitingSession || detachActiveSession }
            ?.versionCode
        for (replacedCode in listOfNotNull(
            current?.versionCode,
            previousCachedCode,
            activeSessionUpdate?.takeIf { detachActiveSession }?.versionCode,
        ).distinct()) {
            if (replacedCode != candidate.versionCode &&
                replacedCode != keptAwaitingSessionVersion &&
                replacedCode != keptActiveSessionVersion &&
                replacedCode != protectedInstallVersion
            ) {
                deleteCachedApk(appContext, replacedCode)
                offerStamps.remove(replacedCode)
            }
        }
        if (replaced != null) discardWithdrawnOffer(appContext, replaced)
        if (abandonAwaitingSession && awaitingSession != null) {
            onSessionDetached(detachActiveSessionLocked(appContext))
            discardWithdrawnOffer(appContext, awaitingSession)
        } else if (detachActiveSession && activeSessionUpdate != null) {
            onSessionDetached(detachActiveSessionLocked(appContext))
            discardWithdrawnOffer(appContext, activeSessionUpdate)
        }
        when (val state = _state.value) {
            is UpdateCheckState.NotConfigured,
            is UpdateCheckState.Idle,
            is UpdateCheckState.UpToDate,
            is UpdateCheckState.Available,
            is UpdateCheckState.Failed,
            is UpdateCheckState.InstallFailed -> {
                _availableBannerUpdate.value = candidate
                _state.value = UpdateCheckState.Available(candidate)
            }
            is UpdateCheckState.NeedsPermission -> {
                _availableBannerUpdate.value = candidate
                if (candidate != state.update) {
                    _state.value = state.copy(update = candidate)
                }
            }
            is UpdateCheckState.AwaitingConfirmation -> if (abandonAwaitingSession) {
                _availableBannerUpdate.value = candidate
                _state.value = UpdateCheckState.Available(candidate)
            }
            else -> Unit
        }
        return true
    }

    /**
     * Apaga a oferta do cache só se a leitura (que deu certo, sem versão válida) prova que o canal a retirou. Ler, decidir e gravar
     * rodam sob [scopeLock], a mesma trava de quem grava a oferta nova ([acceptReadingOfferLocked]): antes o vigia podia gravar a 7
     * entre a leitura e o `null`, e a 7 era apagada (K4b). O APK baixado da versão retirada sai junto (K4f: o vigia acordado com o app
     * fechado só apagava o cache), menos com uma operação em curso: baixar, conferir e instalar usam esse arquivo, e a consulta
     * seguinte decide. Nunca lança.
     */
    private fun clearCachedOfferIfWithdrawn(context: Context?, readingIssuedAt: Long) {
        synchronized(scopeLock) {
            runCatching {
                val store = storeFor(context) ?: return@runCatching
                val cached = store.readCachedUpdate()
                if (cached == null || ManifestReading.provesWithdrawal(offerIssuedAtLocked(store, cached), readingIssuedAt)) {
                    store.writeCachedUpdate(null)
                    if (cached != null && !isOperationRunningLocked()) {
                        deleteCachedApk(context, cached.versionCode)
                        offerStamps.remove(cached.versionCode)
                    }
                }
            }
        }
    }

    /**
     * O canal retirou [update]: apaga a oferta guardada e o APK dela (o arquivo conferido que o "Tentar de novo" instalaria). O cache
     * só é apagado se é DESTA versão: uma 7 que chegou depois e o sobrescreveu não sai com a retirada da 6 (K4a). Nunca lança.
     */
    private fun discardWithdrawnOffer(context: Context?, update: VerifiedUpdate) {
        clearCachedUpdateIfVersion(context, update.versionCode)
        deleteCachedApk(context, update.versionCode)
        offerStamps.remove(update.versionCode)
    }

    /**
     * O vigia consultou em segundo plano e a versão que ele tinha anunciado não está mais no canal: a oferta some da tela
     * também. Sem isto o aviso ficava até 1 h (a abertura do app não repete a rede dentro da janela de 1 h do vigia).
     * Devolve `false` quando a leitura é velha demais para entrar ([admitReading]) e nada mudou.
     */
    internal fun publishBackgroundNoUpdate(context: Context, readingIssuedAt: Long = ManifestReading.UNKNOWN_ISSUED_AT): Boolean {
        if (!selfUpdateEnabled()) return false
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        var abandonedSession = -1
        synchronized(scopeLock) {
            if (!admitReading(appContext, readingIssuedAt)) return false
            abandonedSession = applyNoUpdateAvailableLocked(appContext, clockMillis(), readingIssuedAt)
            clearCachedOfferIfWithdrawn(appContext, readingIssuedAt)
        }
        abandonSessionOutsideLock(appContext, abandonedSession)
        return true
    }

    /**
     * Regra única de retirada por marca d'água no boot pós-Process Death: só descarta quando há
     * carimbo conhecido para a oferta e ele é estritamente anterior ao maior manifesto já lido.
     */
    private fun isWithdrawnByWatermark(offerIssuedAt: Long, watermark: Long): Boolean =
        offerIssuedAt > ManifestReading.UNKNOWN_ISSUED_AT && offerIssuedAt < watermark

    /**
     * Limpa banner e transiciona a tela para `UpToDate` quando [withdrawnUpdate] ainda está visível.
     * Falhas em [refetchReasons] ficam na tela para o usuário consultar o canal novamente. Chamar sob [scopeLock].
     */
    private fun clearWithdrawnOnScreenLocked(
        appContext: Context,
        withdrawnUpdate: VerifiedUpdate,
    ): Int {
        if (_availableBannerUpdate.value?.versionCode == withdrawnUpdate.versionCode) {
            _availableBannerUpdate.value = null
        }
        val current = _state.value
        if (offerOnScreen(current)?.versionCode != withdrawnUpdate.versionCode) {
            return -1
        }
        return when (current) {
            is UpdateCheckState.Available -> {
                awaitingPermissionSettingsReturn = false
                val session = if (activeInstallUpdate?.versionCode == withdrawnUpdate.versionCode) {
                    detachActiveSessionLocked(appContext)
                } else {
                    -1
                }
                _state.value = UpdateCheckState.UpToDate
                session
            }
            is UpdateCheckState.NeedsPermission -> {
                awaitingPermissionSettingsReturn = false
                val session = if (activeInstallUpdate?.versionCode == withdrawnUpdate.versionCode) {
                    detachActiveSessionLocked(appContext)
                } else {
                    -1
                }
                _state.value = UpdateCheckState.UpToDate
                session
            }
            is UpdateCheckState.AwaitingConfirmation -> {
                val session = detachActiveSessionLocked(appContext)
                _state.value = UpdateCheckState.UpToDate
                session
            }
            is UpdateCheckState.InstallFailed -> {
                if (current.reason !in refetchReasons) {
                    val session = if (activeInstallUpdate?.versionCode == withdrawnUpdate.versionCode) {
                        detachActiveSessionLocked(appContext)
                    } else {
                        -1
                    }
                    _state.value = UpdateCheckState.UpToDate
                    session
                } else {
                    -1
                }
            }
            else -> -1
        }
    }

    /**
     * Traz a oferta do cache para a tela. Ler, decidir e gravar rodam sob [scopeLock], a mesma trava de quem grava e retira a oferta (K4p):
     * antes a leitura ficava fora dela, e uma oferta retirada no meio voltava para a tela, ou o `null` de uma oferta vencida apagava a versão
     * válida que o vigia gravou no meio. O `null` só vale para a versão que foi lida.
     */
    private fun hydrateCachedUpdate(appContext: Context) {
        if (!selfUpdateEnabled() || configProvider() == null) return
        var withdrawnWatermark = ManifestReading.UNKNOWN_ISSUED_AT
        var abandonedSession = -1
        synchronized(scopeLock) {
            val store = SharedPrefsUpdateCheckStore(appContext)
            val nowMs = clockMillis()
            val cached = runCatching { store.readCachedUpdate() }.getOrNull()
            if (cached == null) {
                if (!isOperationRunningLocked()) {
                    val onScreen = offerOnScreen(_state.value)
                    if (onScreen != null) {
                        if (isUpdateExpired(onScreen, nowMs) && _state.value !is UpdateCheckState.NeedsPermission) {
                            awaitingPermissionSettingsReturn = false
                            if (activeInstallUpdate?.versionCode == onScreen.versionCode || _state.value is UpdateCheckState.AwaitingConfirmation) {
                                abandonedSession = detachActiveSessionLocked(appContext)
                            }
                            if (_availableBannerUpdate.value?.versionCode == onScreen.versionCode) {
                                _availableBannerUpdate.value = null
                            }
                            deleteCachedApk(appContext, onScreen.versionCode)
                            offerStamps.remove(onScreen.versionCode)
                            _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                        } else {
                            val stamp = offerIssuedAtLocked(store, onScreen)
                            val watermark = store.readMaxManifestIssuedAt()
                            if (isWithdrawnByWatermark(stamp, watermark)) {
                                discardWithdrawnOffer(appContext, onScreen)
                                abandonedSession = clearWithdrawnOnScreenLocked(appContext, onScreen)
                                withdrawnWatermark = watermark
                            }
                        }
                    }
                }
                return@synchronized
            }
            if (cached.versionCode <= installedVersionCodeProvider() || isUpdateExpired(cached, nowMs)) {
                clearCachedUpdateIfVersion(appContext, cached.versionCode)
                if (_availableBannerUpdate.value == cached) {
                    _availableBannerUpdate.value = null
                }
                return@synchronized
            }
            // K4n: o carimbo do disco entra na memória do processo novo junto com a oferta; sem ele, depois de o cache sair (a instalação
            // falhou) a K4a ficava sem como saber o carimbo da oferta que a tela ainda mostra.
            rememberOfferStamp(cached.versionCode, offerIssuedAtLocked(store, cached))
            if (isOperationRunningLocked()) return@synchronized
            // O processo pode ter morrido entre gravar a marca d'água e retirar a oferta: a do disco, mais velha que a marca, já saiu do
            // canal, e "Atualizar agora" a instalaria do disco, sem rede. Se foi só reassinada, a próxima consulta a traz de volta.
            val stamp = offerIssuedAtLocked(store, cached)
            val watermark = store.readMaxManifestIssuedAt()
            if (isWithdrawnByWatermark(stamp, watermark)) {
                discardWithdrawnOffer(appContext, cached)
                abandonedSession = clearWithdrawnOnScreenLocked(appContext, cached)
                // Espelha o ramo `cached == null`: a oferta em tela de OUTRA versão (processo quente) não pode sobreviver só porque o
                // cache retirado era de uma versão diferente. Vencida ou com carimbo conhecido abaixo da marca, ela também sai; sem
                // carimbo (0L) ou ainda válida no canal, fica (K4e/K4m), e uma falha de [refetchReasons] segue na tela.
                val onScreen = offerOnScreen(_state.value)
                if (abandonedSession == -1 && onScreen != null && onScreen.versionCode != cached.versionCode) {
                    if (isUpdateExpired(onScreen, nowMs) && _state.value !is UpdateCheckState.NeedsPermission) {
                        awaitingPermissionSettingsReturn = false
                        if (activeInstallUpdate?.versionCode == onScreen.versionCode || _state.value is UpdateCheckState.AwaitingConfirmation) {
                            abandonedSession = detachActiveSessionLocked(appContext)
                        }
                        if (_availableBannerUpdate.value?.versionCode == onScreen.versionCode) {
                            _availableBannerUpdate.value = null
                        }
                        deleteCachedApk(appContext, onScreen.versionCode)
                        offerStamps.remove(onScreen.versionCode)
                        _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    } else {
                        val onScreenStamp = offerIssuedAtLocked(store, onScreen)
                        if (isWithdrawnByWatermark(onScreenStamp, watermark)) {
                            discardWithdrawnOffer(appContext, onScreen)
                            abandonedSession = clearWithdrawnOnScreenLocked(appContext, onScreen)
                        }
                    }
                }
                withdrawnWatermark = watermark
                return@synchronized
            }
            when (val current = _state.value) {
                is UpdateCheckState.NotConfigured,
                is UpdateCheckState.Idle,
                is UpdateCheckState.Failed,
                is UpdateCheckState.InstallFailed -> {
                    _availableBannerUpdate.value = cached
                    _state.value = UpdateCheckState.Available(cached)
                }
                is UpdateCheckState.NeedsPermission -> {
                    if (cached.versionCode > current.update.versionCode || isUpdateExpired(current.update, nowMs)) {
                        _availableBannerUpdate.value = cached
                        _state.value = current.copy(update = cached)
                    }
                }
                else -> Unit
            }
        }
        abandonSessionOutsideLock(appContext, abandonedSession)
        // O aviso dela sai da bandeja também: tocar nele não acharia versão nenhuma. Fora de [scopeLock], como nas outras retiradas.
        if (withdrawnWatermark > ManifestReading.UNKNOWN_ISSUED_AT) {
            clearWithdrawnNotice(appContext, withdrawnWatermark)
        }
    }

    private fun saveCachedUpdate(context: Context?, update: VerifiedUpdate, manifestIssuedAt: Long) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching { SharedPrefsUpdateCheckStore(target).writeCachedUpdate(update, manifestIssuedAt) }
    }

    private fun recordCheckDone(context: Context?) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching {
            val store = SharedPrefsUpdateCheckStore(target)
            store.writeLastCheckMs(clockMillis())
            store.writeLastFailureMs(0L)
        }
    }

    private fun clearCachedUpdate(context: Context?) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching { SharedPrefsUpdateCheckStore(target).writeCachedUpdate(null) }
    }

    /**
     * Apaga o cache da oferta só se ele ainda é da versão [versionCode] (K4k): o vigia pode ter gravado uma versão mais nova por cima
     * enquanto esta baixava ou era conferida, e o cache da mais nova não sai com a falha da mais velha. Ler e apagar rodam sob
     * [scopeLock], a mesma trava de quem grava a oferta (K4b); ele é reentrante, então vale de dentro e de fora da trava. Nunca lança.
     */
    private fun clearCachedUpdateIfVersion(context: Context?, versionCode: Int) {
        synchronized(scopeLock) {
            runCatching {
                val store = storeFor(context)
                if (store != null && store.readCachedVersionCode() == versionCode) store.writeCachedUpdate(null)
            }
        }
    }

    /** Apaga o cache da oferta só se ele é da versão [maxVersionCode] ou anterior, preservando oferta mais nova. */
    private fun clearCachedUpdateIfAtMost(context: Context?, maxVersionCode: Int) {
        synchronized(scopeLock) {
            runCatching {
                val store = storeFor(context)
                val cachedVersion = store?.readCachedVersionCode() ?: -1
                if (store != null && cachedVersion in 1..maxVersionCode) store.writeCachedUpdate(null)
            }
        }
    }

    private fun savePendingPermissionReturn(
        context: Context?,
        versionCode: Int,
        requestedAtMs: Long,
        requestedAtElapsedMs: Long? = null,
        bootCount: Int? = null,
    ) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching {
            SharedPrefsUpdateCheckStore(target).writePendingPermissionReturn(
                versionCode = versionCode,
                requestedAtMs = requestedAtMs,
                requestedAtElapsedMs = requestedAtElapsedMs,
                bootCount = bootCount,
            )
        }
    }

    private fun clearPendingPermissionReturn(context: Context?) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching { SharedPrefsUpdateCheckStore(target).clearPendingPermissionReturn() }
    }

    private fun clearPendingPermissionReturnIfVersion(context: Context?, versionCode: Int) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching {
            val store = SharedPrefsUpdateCheckStore(target)
            if (store.readPendingPermissionReturn()?.versionCode == versionCode) {
                store.clearPendingPermissionReturn()
            }
        }
    }

    /** Abandona sessão/confirmação, apaga APK órfão e marca a oferta vencida como [UpdateErrorKind.EXPIRED]. Chamar sob [scopeLock]. */
    private fun expireUpdateLocked(appContext: Context, expiredUpdate: VerifiedUpdate): Int {
        awaitingPermissionSettingsReturn = false
        val abandoned = detachActiveSessionLocked(appContext)
        val banner = _availableBannerUpdate.value
        if (banner == expiredUpdate || (banner != null && isUpdateExpired(banner, clockMillis()))) {
            _availableBannerUpdate.value = null
        }
        clearCachedUpdateIfVersion(appContext, expiredUpdate.versionCode)
        clearPendingPermissionReturn(appContext)
        if (!isOperationRunningLocked()) {
            deleteCachedApk(appContext, expiredUpdate.versionCode)
            offerStamps.remove(expiredUpdate.versionCode)
        }
        _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
        return abandoned
    }

    private fun nonWithdrawnCachedOfferLocked(
        store: SharedPrefsUpdateCheckStore?,
        excludedVersionCode: Int,
        watermark: Long,
    ): VerifiedUpdate? = validCachedOfferLocked(store)?.takeIf { candidate ->
        if (candidate.versionCode == excludedVersionCode) return@takeIf false
        val candidateStamp = offerIssuedAtLocked(store, candidate)
        !(candidateStamp > ManifestReading.UNKNOWN_ISSUED_AT && candidateStamp < watermark)
    }

    private fun transitionAfterWithdrawnOfferLocked(
        store: SharedPrefsUpdateCheckStore?,
        withdrawnVersionCode: Int,
        otherCached: VerifiedUpdate?,
    ) {
        if (otherCached != null) {
            rememberOfferStamp(otherCached.versionCode, offerIssuedAtLocked(store, otherCached))
            _availableBannerUpdate.value = otherCached
            _state.value = UpdateCheckState.Available(otherCached)
        } else {
            if (_availableBannerUpdate.value?.versionCode == withdrawnVersionCode) {
                _availableBannerUpdate.value = null
            }
            _state.value = UpdateCheckState.UpToDate
        }
    }

    internal fun noteAppContext(context: Context) {
        val appContext = context.applicationContext ?: context
        if (lastAppContext == null) {
            lastAppContext = appContext
        }
    }

    internal fun publishBackgroundUpdate(
        context: Context,
        update: VerifiedUpdate,
        manifestIssuedAt: Long = ManifestReading.UNKNOWN_ISSUED_AT,
    ): Boolean {
        if (!selfUpdateEnabled()) return false
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        val nowMs = clockMillis()
        if (update.versionCode <= installedVersionCodeProvider() || isUpdateExpired(update, nowMs)) return false
        var abandonedSession = -1
        val accepted = synchronized(scopeLock) {
            acceptReadingOfferLocked(appContext, update, manifestIssuedAt) { abandonedSession = it }
        }
        abandonSessionOutsideLock(appContext, abandonedSession)
        return accepted
    }

    /**
     * Versão Play instalada por cima do APK (mesma chave): apaga o alarme de ~4 h, o aviso de versão nova,
     * a oferta guardada em cache, eventual sessão de instalação persistida e a pasta `filesDir/updates/`
     * inteira que o atualizador antigo deixou. Sem efeito onde o atualizador próprio vale.
     */
    fun clearInheritedUpdaterIfDisabled(context: Context) {
        if (selfUpdateEnabled()) return
        val appContext = context.applicationContext ?: context
        UpdateBackgroundCheck.cancelAlarm(appContext)
        runCatching { UpdateNotification(appContext).clear() }
        runCatching { SharedPrefsUpdateCheckStore(appContext).writeCachedUpdate(null) }
        runCatching { SharedPrefsUpdateCheckStore(appContext).clearActiveInstallSession() }
        runCatching { UpdateCleanup.updatesDir(appContext).deleteRecursively() }
    }

    fun ensureStartupCleanup(context: Context) {
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        // K5: grava a semente (cache ou aviso de uma versão anterior do app) antes de a limpeza abaixo poder apagá-los.
        runCatching { storeFor(appContext)?.let { admitReading(appContext, it.readMaxManifestIssuedAt()) } }
        UpdateNotification.clearIfInstalled(appContext, installedVersionCodeProvider())
        if (!downloadActive.get() && startupCleanupDone.compareAndSet(false, true)) {
            runCatching {
                UpdateCleanup.cleanOldUpdates(
                    updatesDir = UpdateCleanup.updatesDir(appContext),
                    installedVersionCode = installedVersionCodeProvider(),
                )
            }
        }
        // Reidrata/valida a sessão antes de hydrateCachedUpdate apagar um cache retirado por marca d'água:
        // assim offerIssuedAtLocked ainda enxerga o carimbo gravado no cache da mesma versão.
        hydrateActiveInstallSession(appContext)
        hydrateCachedUpdate(appContext)
    }

    /**
     * Faxina de APKs antigos e arquivos `.part` após `ACTION_MY_PACKAGE_REPLACED`.
     * Roda sob [scopeLock] e não faz nada enquanto houver operação em andamento, evitando
     * apagar `.part` de um download ativo.
     */
    internal fun cleanOldUpdatesAfterPackageReplaced(context: Context): Int {
        val appContext = context.applicationContext ?: context
        return synchronized(scopeLock) {
            if (isOperationRunningLocked()) {
                0
            } else {
                runCatching {
                    UpdateCleanup.cleanOldUpdates(
                        updatesDir = UpdateCleanup.updatesDir(appContext),
                        installedVersionCode = installedVersionCodeProvider(),
                    )
                }.getOrDefault(0)
            }
        }
    }

    /**
     * Reidrata após Process Death uma sessão do `PackageInstaller` ainda aberta no sistema.
     * Só consulta `packageInstaller.mySessions` quando há sessão persistida em disco.
     */
    private fun hydrateActiveInstallSession(appContext: Context) {
        if (!selfUpdateEnabled() || configProvider() == null) return
        val store = storeFor(appContext) ?: return
        val persisted = runCatching { store.readActiveInstallSession() }.getOrNull() ?: return
        val liveSessionIds = runCatching {
            appContext.packageManager.packageInstaller.mySessions.mapTo(HashSet()) { it.sessionId }
        }.getOrNull()
        val nowMs = clockMillis()
        val installedVersion = installedVersionCodeProvider()
        val stillValid = persisted.update.versionCode > installedVersion && !isUpdateExpired(persisted.update, nowMs)
        var abandonedSession = -1
        synchronized(scopeLock) {
            if (activeSessionId != -1 || isOperationRunningLocked()) return@synchronized
            val stamp = offerIssuedAtLocked(store, persisted.update)
            val watermark = store.readMaxManifestIssuedAt()
            if (!stillValid || isWithdrawnByWatermark(stamp, watermark)) {
                store.clearActiveInstallSession()
                if (liveSessionIds != null && persisted.sessionId in liveSessionIds) {
                    abandonedSession = persisted.sessionId
                }
                return@synchronized
            }
            if (liveSessionIds != null && persisted.sessionId !in liveSessionIds) {
                store.clearActiveInstallSession()
                return@synchronized
            }
            rememberOfferStamp(persisted.update.versionCode, stamp)
            activeSessionId = persisted.sessionId
            syntheticTestSessionId = -1
            activeInstallUpdate = persisted.update
        }
        abandonSessionOutsideLock(appContext, abandonedSession)
    }

    fun checkForUpdates(context: Context? = null) {
        if (!selfUpdateEnabled()) return
        val appContext = context?.let { it.applicationContext ?: it }
        if (appContext != null) {
            lastAppContext = appContext
        }
        val activeConfig = configProvider() ?: return
        synchronized(scopeLock) {
            if (isOperationRunningLocked()) return
            awaitingPermissionSettingsReturn = false
            val previousSessionId = detachActiveSessionLocked(appContext)
            _state.value = UpdateCheckState.Checking
            val job = workScope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    abandonSessionOutsideLock(appContext, previousSessionId)
                    val reading = readManifest(activeConfig)
                    val candidate = reading.update
                    coroutineContext.ensureActive()
                    var withdrawnContext: Context? = null
                    var withdrawn = false
                    synchronized(scopeLock) {
                        if (activeJob === self) {
                            activeJob = null
                            val targetContext = appContext ?: lastAppContext
                            if (!admitReading(targetContext, reading.issuedAt)) {
                                // K5: leitura velha não prova nada, nem que o app está em dia: fica a oferta que o canal ainda tem ou "tente mais tarde".
                                val offer = offerAfterStaleReadingLocked(targetContext)
                                _availableBannerUpdate.value = offer
                                _state.value = offer?.let { UpdateCheckState.Available(it) } ?: UpdateCheckState.Failed(UpdateErrorKind.OUT_OF_VALIDITY)
                                return@synchronized
                            }
                            // Consulta manual que chegou ao fim: abrir o app e o vigia não repetem a rede dentro da hora.
                            // Só no sucesso: com falha de rede a próxima abertura ainda tenta.
                            recordCheckDone(targetContext)
                            if (candidate == null) {
                                // K4c: a mesma regra do carimbo das outras rotas. Um CDN atrasado também responde "sem versão nova", com
                                // um manifesto mais velho que o da oferta: isso não a retira. Quando a retirada é provada, sai tudo, o APK baixado junto.
                                val store = storeFor(targetContext)
                                val offer = currentOfferLocked(store)
                                if (offer == null || ManifestReading.provesWithdrawal(offerIssuedAtLocked(store, offer), reading.issuedAt)) {
                                    _availableBannerUpdate.value = null
                                    if (offer != null) discardWithdrawnOffer(targetContext, offer) else clearCachedUpdate(targetContext)
                                    _state.value = UpdateCheckState.UpToDate
                                    // A oferta que o cache guarda pode ser de OUTRA versão que a da tela: ela tem a prova dela.
                                    clearCachedOfferIfWithdrawn(targetContext, reading.issuedAt)
                                    withdrawn = true
                                    withdrawnContext = targetContext
                                } else {
                                    val kept = newestKnownOfferLocked(store) ?: offer
                                    _availableBannerUpdate.value = kept
                                    _state.value = UpdateCheckState.Available(kept)
                                }
                            } else {
                                val store = storeFor(targetContext)
                                val current = currentOfferLocked(store)
                                val currentStamp = current?.let { offerIssuedAtLocked(store, it) } ?: ManifestReading.UNKNOWN_ISSUED_AT
                                val replaced = current?.takeIf { candidate.versionCode < it.versionCode }
                                if (current != null && isStaleAgainstKnownOffers(store, candidate, reading.issuedAt, current)) {
                                    // K4d, K4j e K4l: leitura atrasada que oferece outra versão (menor ou maior): a oferta conhecida mais nova fica, na tela e no cache.
                                    val kept = newestKnownOfferLocked(store) ?: current
                                    _availableBannerUpdate.value = kept
                                    _state.value = UpdateCheckState.Available(kept)
                                } else {
                                    if (current != null) rememberOfferStamp(current.versionCode, currentStamp)
                                    validCachedOfferLocked(store)?.let { rememberOfferStamp(it.versionCode, offerIssuedAtLocked(store, it)) }
                                    rememberOfferStamp(candidate.versionCode, reading.issuedAt)
                                    _availableBannerUpdate.value = candidate
                                    saveCachedUpdate(targetContext, candidate, reading.issuedAt)
                                    _state.value = UpdateCheckState.Available(candidate)
                                    if (replaced != null) discardWithdrawnOffer(targetContext, replaced)
                                }
                            }
                        }
                    }
                    // Fora da trava da tela: consulta manual que deu certo e não achou versão tira o aviso da versão retirada (como o vigia).
                    if (withdrawn) clearWithdrawnNotice(withdrawnContext, reading.issuedAt)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (!coroutineContext.isActive) {
                        throw CancellationException("Update check cancelled").apply { initCause(error) }
                    }
                    synchronized(scopeLock) {
                        if (activeJob === self) {
                            activeJob = null
                            val kind = classifyUpdateError(error)
                            if (kind == UpdateErrorKind.SECURITY_REJECTED || kind == UpdateErrorKind.OUT_OF_VALIDITY) {
                                _availableBannerUpdate.value = null
                                clearCachedUpdate(appContext ?: lastAppContext)
                            }
                            _state.value = UpdateCheckState.Failed(kind)
                        }
                    }
                } finally {
                    synchronized(scopeLock) {
                        if (activeJob === self) {
                            activeJob = null
                            if (_state.value is UpdateCheckState.Checking) {
                                _state.value = UpdateCheckState.Idle
                            }
                        }
                    }
                }
            }
            activeJob = job
            job.start()
        }
    }

    /**
     * O toque em "Atualizar agora" (K4q): o botão vem de um retrato da tela (Compose); entre o toque e a trava o vigia pode ter retirado
     * a versão ou trocado a oferta. Sob [scopeLock], só inicia se a tela AINDA mostra essa versão. É a mesma ideia do "Tentar de novo"
     * (`onSecondaryAction`), que decide sob a trava com o estado de agora.
     */
    fun startUpdateIfShown(context: Context, shown: VerifiedUpdate) {
        if (!selfUpdateEnabled()) return
        val sessionToAbandon = synchronized(scopeLock) {
            if ((_state.value as? UpdateCheckState.Available)?.update != shown) return
            startUpdateLocked(context, shown)
        }
        abandonSessionOutsideLock(context, sessionToAbandon)
    }

    /** Iniciado somente pelo toque explícito da dona em "Atualizar agora" ou "Tentar de novo". */
    fun startUpdate(context: Context, update: VerifiedUpdate) {
        if (!selfUpdateEnabled()) return
        val sessionToAbandon = synchronized(scopeLock) { startUpdateLocked(context, update) }
        abandonSessionOutsideLock(context, sessionToAbandon)
    }

    /** Deve ser chamado com [scopeLock] adquirido. Devolve `sessionId` para abandonar fora da trava. */
    private fun startUpdateLocked(context: Context, update: VerifiedUpdate): Int {
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        if (isOperationRunningLocked()) return -1
        awaitingPermissionSettingsReturn = false
        if (isUpdateExpired(update, clockMillis())) {
            val sessionToAbandon = detachActiveSessionLocked(appContext)
            _availableBannerUpdate.value = null
            clearCachedUpdate(appContext)
            _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
            return sessionToAbandon
        }
        if (!canInstallChecker(appContext)) {
            val sessionToAbandon = detachActiveSessionLocked(appContext)
            _state.value = UpdateCheckState.NeedsPermission(update)
            return sessionToAbandon
        }
        beginDownloadVerifyAndInstallLocked(appContext, update)
        return -1
    }

    fun openPermissionSettings(context: Context) {
        if (!selfUpdateEnabled()) return
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        val boot = runCatching {
            StoppedWithoutWarning.bootCountProvider(appContext)
        }.getOrDefault(-1)
        val current = synchronized(scopeLock) {
            val state = _state.value as? UpdateCheckState.NeedsPermission ?: return
            awaitingPermissionSettingsReturn = true
            val elapsed = if (boot >= 0) elapsedClock() else null
            savePendingPermissionReturn(
                context = appContext,
                versionCode = state.update.versionCode,
                requestedAtMs = clockMillis(),
                requestedAtElapsedMs = elapsed,
                bootCount = boot.takeIf { it >= 0 },
            )
            state
        }
        val opened = try {
            permissionSettingsOpener(context)
        } catch (error: Throwable) {
            synchronized(scopeLock) {
                awaitingPermissionSettingsReturn = false
                clearPendingPermissionReturn(appContext)
            }
            throw error
        }
        if (!opened) {
            synchronized(scopeLock) {
                awaitingPermissionSettingsReturn = false
                clearPendingPermissionReturn(appContext)
                // K4q: só vira falha se a tela ainda espera a permissão DESSA versão; uma retirada no meio fica "atualizado".
                if ((_state.value as? UpdateCheckState.NeedsPermission)?.update == current.update) {
                    enterInstallFailedLocked(
                        context = appContext,
                        reason = UpdateFailureReason.PERMISSION_SETTINGS_UNAVAILABLE,
                        update = current.update,
                    )
                }
            }
        }
    }

    private data class PendingConfirmationLaunch(
        val intent: Intent,
        val sessionId: Int,
        val update: VerifiedUpdate?,
    )

    private data class PermissionResumeCheck(
        val update: VerifiedUpdate,
        val returnedFromSettings: Boolean,
        val fromPersisted: Boolean,
    )

    /**
     * Chamado no `ON_RESUME` do `UpdatePanel`:
     * - abre uma única vez o `confirmIntent` guardado se o diálogo de instalação se perdeu em segundo plano;
     * - ou confere de novo a permissão ao voltar dos Ajustes.
     *
     * Adquire [scopeLock] antes de [confirmLock] (mesma ordem de [handleInstallEvent] e [onSecondaryAction])
     * apenas para validar/extrair o estado; `startActivity`, `abandonSession` e `canRequestPackageInstalls`
     * rodam FORA de [scopeLock] para nunca travar a Main Thread em IPCs lentos.
     */
    fun onResumeInUpdatePanel(context: Context) {
        if (!selfUpdateEnabled()) return
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        var expiredSessionToAbandon = -1
        var needsPermissionCheck: PermissionResumeCheck? = null
        val confirmToLaunch = synchronized(scopeLock) {
            val pending = synchronized(confirmLock) {
                isPanelResumed = true
                val current = _state.value as? UpdateCheckState.AwaitingConfirmation
                if (current != null &&
                    pendingConfirmForResume &&
                    pendingConfirmIntent != null
                ) {
                    val intent = pendingConfirmIntent!!
                    pendingConfirmIntent = null
                    pendingConfirmForResume = false
                    if (activeSessionId != -1) {
                        PendingConfirmationLaunch(
                            intent = intent,
                            sessionId = activeSessionId,
                            update = activeInstallUpdate ?: current.update,
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
            if (pending != null) {
                val expectedUpdate = pending.update
                if (expectedUpdate != null && isUpdateExpired(expectedUpdate, clockMillis())) {
                    val currentUpdate = activeInstallUpdate
                        ?: (_state.value as? UpdateCheckState.AwaitingConfirmation)?.update
                    if (activeSessionId == pending.sessionId && currentUpdate == expectedUpdate) {
                        expiredSessionToAbandon = detachActiveSessionLocked(appContext)
                        if (_availableBannerUpdate.value == expectedUpdate) {
                            _availableBannerUpdate.value = null
                        }
                        clearCachedUpdateIfVersion(appContext, expectedUpdate.versionCode)
                        clearPendingPermissionReturn(appContext)
                        _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    }
                    null
                } else {
                    pending
                }
            } else {
                val latest = _state.value as? UpdateCheckState.NeedsPermission
                if (latest != null && !isOperationRunningLocked()) {
                    val returnedFromSettings = awaitingPermissionSettingsReturn
                    awaitingPermissionSettingsReturn = false
                    if (isUpdateExpired(latest.update, clockMillis())) {
                        expiredSessionToAbandon = detachActiveSessionLocked(appContext)
                        _availableBannerUpdate.value = null
                        clearCachedUpdate(appContext)
                        clearPendingPermissionReturn(appContext)
                        _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    } else {
                        needsPermissionCheck = PermissionResumeCheck(
                            update = latest.update,
                            returnedFromSettings = returnedFromSettings,
                            fromPersisted = false,
                        )
                    }
                }
                null
            }
        }

        if (expiredSessionToAbandon != -1) {
            abandonSessionOutsideLock(appContext, expiredSessionToAbandon)
            return
        }
        if (confirmToLaunch != null) {
            if (!isInstallSessionAlive(appContext, confirmToLaunch.sessionId)) {
                cleanupDeadInstallSession(appContext, confirmToLaunch.sessionId)
                return
            }
            launchStoredConfirmation(context, confirmToLaunch)
            return
        }
        if (needsPermissionCheck == null) {
            // Processo recriado após mudar a permissão: o ON_RESUME pode chegar antes de runStartupTasks hidratar o cache.
            val pendingBeforeHydrate = runCatching {
                storeFor(appContext)?.readPendingPermissionReturnWindow()
            }.getOrNull()
            if (pendingBeforeHydrate != null) {
                if (_state.value is UpdateCheckState.NotConfigured || _state.value is UpdateCheckState.Idle) {
                    hydrateCachedUpdate(appContext)
                }
                val preReadBoot = if (pendingBeforeHydrate.bootCount != null) {
                    runCatching { StoppedWithoutWarning.bootCountProvider(appContext) }.getOrDefault(-1)
                } else {
                    -1
                }
                val expiredAfterHydrate = synchronized(scopeLock) {
                    if (isOperationRunningLocked()) return@synchronized -1
                    val latest = _state.value as? UpdateCheckState.NeedsPermission
                    if (latest != null) {
                        val returnedFromSettings = awaitingPermissionSettingsReturn
                        awaitingPermissionSettingsReturn = false
                        if (isUpdateExpired(latest.update, clockMillis())) {
                            expireUpdateLocked(appContext, latest.update)
                        } else {
                            needsPermissionCheck = PermissionResumeCheck(
                                update = latest.update,
                                returnedFromSettings = returnedFromSettings,
                                fromPersisted = false,
                            )
                            -1
                        }
                    } else {
                        val store = storeFor(appContext)
                        val window = store?.let { runCatching { it.readPendingPermissionReturnWindow() }.getOrNull() }
                        if (store != null && window != null) {
                            val pendingReturn = window.pending
                            val nowMs = clockMillis()
                            val available = (_state.value as? UpdateCheckState.Available)?.update
                            val currentBoot = if (window.bootCount != null &&
                                window.bootCount == pendingBeforeHydrate.bootCount
                            ) {
                                preReadBoot
                            } else {
                                -1
                            }
                            val withinWindow = if (window.bootCount != null &&
                                window.requestedAtElapsedMs != null &&
                                currentBoot >= 0
                            ) {
                                if (currentBoot != window.bootCount) {
                                    false
                                } else {
                                    val nowElapsed = elapsedClock()
                                    nowElapsed >= window.requestedAtElapsedMs &&
                                        (nowElapsed - window.requestedAtElapsedMs) < PERMISSION_RETURN_TIMEOUT_MS
                                }
                            } else {
                                nowMs >= pendingReturn.requestedAtMs &&
                                    (nowMs - pendingReturn.requestedAtMs) < PERMISSION_RETURN_TIMEOUT_MS
                            }
                            val awaitingHydration = withinWindow &&
                                available == null &&
                                (_state.value is UpdateCheckState.NotConfigured ||
                                    _state.value is UpdateCheckState.Idle) &&
                                validCachedOfferLocked(store) != null
                            if (!awaitingHydration) {
                                // Consome a marca uma única vez: usada, velha, permissão negada ou oferta trocada, nunca fica pendente.
                                runCatching { store.clearPendingPermissionReturn() }
                            }
                            if (withinWindow &&
                                available != null &&
                                available.versionCode == pendingReturn.versionCode &&
                                available.versionCode > installedVersionCodeProvider()
                            ) {
                                if (isUpdateExpired(available, nowMs)) {
                                    expireUpdateLocked(appContext, available)
                                } else {
                                    needsPermissionCheck = PermissionResumeCheck(
                                        update = available,
                                        returnedFromSettings = true,
                                        fromPersisted = true,
                                    )
                                    -1
                                }
                            } else {
                                -1
                            }
                        } else {
                            -1
                        }
                    }
                }
                if (expiredAfterHydrate != -1) {
                    abandonSessionOutsideLock(appContext, expiredAfterHydrate)
                    return
                }
            }
        }
        val permissionPending = needsPermissionCheck ?: return
        val canInstall = canInstallChecker(appContext)
        val sessionToAbandon = synchronized(scopeLock) {
            if (isOperationRunningLocked()) return@synchronized -1
            if (permissionPending.fromPersisted) {
                val available = (_state.value as? UpdateCheckState.Available)?.update
                    ?: return@synchronized -1
                if (available != permissionPending.update) {
                    return@synchronized -1
                }
                if (isUpdateExpired(available, clockMillis())) {
                    expireUpdateLocked(appContext, available)
                } else if (canInstall) {
                    beginDownloadVerifyAndInstallLocked(appContext, available)
                    -1
                } else {
                    _state.value = UpdateCheckState.NeedsPermission(available, permissionStillDenied = true)
                    -1
                }
            } else {
                val latest = _state.value as? UpdateCheckState.NeedsPermission ?: return@synchronized -1
                if (latest.update != permissionPending.update) {
                    return@synchronized -1
                }
                if (isUpdateExpired(latest.update, clockMillis())) {
                    val id = detachActiveSessionLocked(appContext)
                    _availableBannerUpdate.value = null
                    clearCachedUpdate(appContext)
                    clearPendingPermissionReturn(appContext)
                    _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    id
                } else if (canInstall) {
                    clearPendingPermissionReturn(appContext)
                    beginDownloadVerifyAndInstallLocked(appContext, latest.update)
                    -1
                } else if (permissionPending.returnedFromSettings) {
                    clearPendingPermissionReturn(appContext)
                    _state.value = latest.copy(permissionStillDenied = true)
                    -1
                } else {
                    -1
                }
            }
        }
        abandonSessionOutsideLock(appContext, sessionToAbandon)
    }

    /** Chamado no `ON_PAUSE` / `onDispose` do `UpdatePanel` para saber quando o painel saiu de foco. */
    fun onPauseInUpdatePanel() {
        synchronized(confirmLock) {
            isPanelResumed = false
        }
    }

    /**
     * A decisão (ler o estado da tela) e a ação (consultar, baixar, instalar) rodam sob [scopeLock], a mesma trava da retirada de uma
     * oferta (K3c). `startActivity` e `abandonSession` acontecem logo depois, fora de [scopeLock].
     */
    fun onSecondaryAction(context: Context) {
        if (!selfUpdateEnabled()) return
        var sessionToAbandon = -1
        val confirmToLaunch = synchronized(scopeLock) {
            onSecondaryActionLocked(context) { sessionToAbandon = it }
        }
        abandonSessionOutsideLock(context, sessionToAbandon)
        if (confirmToLaunch != null) {
            launchStoredConfirmation(context, confirmToLaunch)
        }
    }

    private fun onSecondaryActionLocked(
        context: Context,
        onSessionDetached: (Int) -> Unit,
    ): PendingConfirmationLaunch? {
        val appContext = context.applicationContext ?: context
        lastAppContext = appContext
        when (val current = _state.value) {
            is UpdateCheckState.Checking,
            is UpdateCheckState.Preparing,
            is UpdateCheckState.Downloading,
            is UpdateCheckState.Verifying -> return null
            is UpdateCheckState.AwaitingConfirmation -> {
                val confirmToLaunch = synchronized(confirmLock) {
                    val intent = pendingConfirmIntent
                    pendingConfirmIntent = null
                    pendingConfirmForResume = false
                    intent?.let {
                        PendingConfirmationLaunch(
                            intent = it,
                            sessionId = activeSessionId,
                            update = activeInstallUpdate ?: current.update,
                        )
                    }
                }
                if (confirmToLaunch != null) {
                    val expectedUpdate = confirmToLaunch.update
                    if (expectedUpdate != null && isUpdateExpired(expectedUpdate, clockMillis())) {
                        val currentUpdate = activeInstallUpdate
                            ?: (_state.value as? UpdateCheckState.AwaitingConfirmation)?.update
                        if (activeSessionId == confirmToLaunch.sessionId && currentUpdate == expectedUpdate) {
                            onSessionDetached(detachActiveSessionLocked(appContext))
                            if (_availableBannerUpdate.value == expectedUpdate) {
                                _availableBannerUpdate.value = null
                            }
                            clearCachedUpdateIfVersion(appContext, expectedUpdate.versionCode)
                            _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                        }
                        return null
                    }
                    return confirmToLaunch
                } else {
                    onSessionDetached(startUpdateLocked(context, current.update))
                    return null
                }
            }
            is UpdateCheckState.InstallFailed -> {
                if (current.reason in refetchReasons || isUpdateExpired(current.update, clockMillis())) {
                    deleteCachedApk(appContext, current.update.versionCode)
                    if (_availableBannerUpdate.value == current.update) {
                        _availableBannerUpdate.value = null
                    }
                    clearCachedUpdateIfVersion(appContext, current.update.versionCode)
                    checkForUpdates(appContext)
                } else {
                    onSessionDetached(startUpdateLocked(context, current.update))
                }
                return null
            }
            else -> {
                checkForUpdates(appContext)
                return null
            }
        }
    }

    private fun isInstallSessionAlive(context: Context, sessionId: Int): Boolean {
        if (sessionId < 0) return false
        val checker = sessionInfoChecker
        if (checker === defaultSessionInfoChecker && sessionId == syntheticTestSessionId) {
            return true
        }
        return checker(context, sessionId)
    }

    /**
     * Reconcilia uma sessão de instalação morta detectada fora de [scopeLock] no `ON_RESUME`.
     * Só limpa se [expectedSessionId] continuar sendo `activeSessionId`, sem operação em curso e
     * ainda em [UpdateCheckState.AwaitingConfirmation]. Abandona a sessão sob [scopeLock] e
     * executa IPC (`sessionAbandoner` e `clearWithdrawnNotice`) fora de [scopeLock].
     */
    private fun cleanupDeadInstallSession(context: Context, expectedSessionId: Int) {
        if (expectedSessionId < 0) return
        val appContext = context.applicationContext ?: context
        var withdrawnWatermark = ManifestReading.UNKNOWN_ISSUED_AT
        val abandoned = synchronized(scopeLock) {
            if (activeSessionId != expectedSessionId || isOperationRunningLocked()) {
                return@synchronized -1
            }
            val current = _state.value as? UpdateCheckState.AwaitingConfirmation
                ?: return@synchronized -1
            val update = current.update
            val nowMs = clockMillis()
            val installedVersion = installedVersionCodeProvider()
            val store = storeFor(appContext)
            val watermark = store?.readMaxManifestIssuedAt() ?: ManifestReading.UNKNOWN_ISSUED_AT
            if (update.versionCode <= installedVersion) {
                awaitingPermissionSettingsReturn = false
                val otherCached = nonWithdrawnCachedOfferLocked(
                    store = store,
                    excludedVersionCode = update.versionCode,
                    watermark = watermark,
                )
                val session = detachActiveSessionLocked(appContext)
                clearCachedUpdateIfAtMost(appContext, update.versionCode)
                clearPendingPermissionReturnIfVersion(appContext, update.versionCode)
                deleteCachedApk(appContext, update.versionCode)
                offerStamps.remove(update.versionCode)
                transitionAfterWithdrawnOfferLocked(store, update.versionCode, otherCached)
                return@synchronized session
            }
            if (isUpdateExpired(update, nowMs)) {
                return@synchronized expireUpdateLocked(appContext, update)
            }
            val stamp = offerIssuedAtLocked(store, update)
            if (stamp > ManifestReading.UNKNOWN_ISSUED_AT && stamp < watermark) {
                val otherCached = nonWithdrawnCachedOfferLocked(
                    store = store,
                    excludedVersionCode = update.versionCode,
                    watermark = watermark,
                )
                val session = detachActiveSessionLocked(appContext)
                discardWithdrawnOffer(appContext, update)
                transitionAfterWithdrawnOfferLocked(store, update.versionCode, otherCached)
                if (otherCached == null) withdrawnWatermark = watermark
                return@synchronized session
            }
            val newerCached = nonWithdrawnCachedOfferLocked(
                store = store,
                excludedVersionCode = update.versionCode,
                watermark = watermark,
            )?.takeIf { it.versionCode > update.versionCode }
            if (newerCached != null) {
                val session = detachActiveSessionLocked(appContext)
                discardWithdrawnOffer(appContext, update)
                rememberOfferStamp(newerCached.versionCode, offerIssuedAtLocked(store, newerCached))
                _availableBannerUpdate.value = newerCached
                _state.value = UpdateCheckState.Available(newerCached)
                return@synchronized session
            }
            rememberOfferStamp(update.versionCode, stamp)
            val session = detachActiveSessionLocked(appContext)
            _availableBannerUpdate.value = update
            _state.value = UpdateCheckState.Available(update)
            session
        }
        abandonSessionOutsideLock(appContext, abandoned)
        if (withdrawnWatermark > ManifestReading.UNKNOWN_ISSUED_AT) {
            clearWithdrawnNotice(appContext, withdrawnWatermark)
        }
    }

    /** Abre o `confirmIntent` FORA de [scopeLock] e revalida o token de sessão/oferta caso a abertura falhe. */
    private fun launchStoredConfirmation(
        context: Context,
        launch: PendingConfirmationLaunch,
    ) {
        val failure = UpdateInstaller.launchConfirmationIntent(context, launch.intent) ?: return
        val appContext = context.applicationContext ?: context
        val sessionToAbandon = synchronized(scopeLock) {
            val afterUpdate = activeInstallUpdate
                ?: (_state.value as? UpdateCheckState.AwaitingConfirmation)?.update
            if (activeSessionId != launch.sessionId || afterUpdate != launch.update) {
                return@synchronized -1
            }
            val id = detachActiveSessionLocked(appContext)
            if (afterUpdate != null) {
                enterInstallFailedLocked(appContext, failure, afterUpdate)
            }
            id
        }
        abandonSessionOutsideLock(appContext, sessionToAbandon)
    }

    private fun clearPendingConfirmation() {
        synchronized(confirmLock) {
            pendingConfirmIntent = null
            pendingConfirmForResume = false
        }
    }

    private fun deleteCachedApk(context: Context?, versionCode: Int) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext ?: return
        runCatching {
            val updatesDir = UpdateCleanup.updatesDir(target)
            File(updatesDir, "$versionCode.apk").delete()
            File(updatesDir, "$versionCode.apk.part").delete()
        }
    }

    /** Chamar sob [scopeLock]. Para motivos fora de [refetchReasons], preserva APK e cache. */
    private fun enterInstallFailedLocked(context: Context?, reason: UpdateFailureReason, update: VerifiedUpdate) {
        if (reason in refetchReasons) {
            deleteCachedApk(context, update.versionCode)
            if (_availableBannerUpdate.value == update) {
                _availableBannerUpdate.value = null
            }
            clearCachedUpdateIfVersion(context, update.versionCode)
        }
        _state.value = UpdateCheckState.InstallFailed(reason, update)
    }

    /** Desanexa a sessão ativa em RAM e no store (sempre sob [scopeLock]); abandono IPC ocorre fora do lock. */
    private fun detachActiveSessionLocked(context: Context?): Int {
        clearPendingConfirmation()
        activeInstallToken += 1L
        val previousId = activeSessionId
        activeSessionId = -1
        syntheticTestSessionId = -1
        activeInstallUpdate = null
        storeFor(context)?.let { runCatching { it.clearActiveInstallSession() } }
        return previousId
    }

    private data class WithdrawalAbort(
        val aborted: Boolean,
        val abandonedSessionId: Int = -1,
    )

    /**
     * Verifica sob [scopeLock] se [update] foi retirada pela marca d'água ou substituída no cache por
     * outra versão com carimbo estritamente maior enquanto baixava/conferia o APK. Quando abortada,
     * remove o APK de [update], limpa seu carimbo em RAM, desanexa a sessão ativa e promove a oferta
     * válida do cache ou volta para `UpToDate`.
     */
    private fun abortIfWithdrawnBeforeInstallLocked(
        appContext: Context,
        store: SharedPrefsUpdateCheckStore?,
        update: VerifiedUpdate,
        apkFile: File?,
    ): WithdrawalAbort {
        val offerStamp = offerIssuedAtLocked(store, update)
        val watermark = store?.readMaxManifestIssuedAt() ?: ManifestReading.UNKNOWN_ISSUED_AT
        val withdrawnByWatermark = isWithdrawnByWatermark(offerStamp, watermark)
        val cached = validCachedOfferLocked(store)
        val cachedOther = cached?.takeIf { it.versionCode != update.versionCode }
        val cachedOtherStamp = cachedOther?.let { offerIssuedAtLocked(store, it) } ?: ManifestReading.UNKNOWN_ISSUED_AT
        val supersededByCache = cachedOther != null &&
            cachedOtherStamp > ManifestReading.UNKNOWN_ISSUED_AT &&
            cachedOtherStamp > offerStamp &&
            !isWithdrawnByWatermark(cachedOtherStamp, watermark)
        if (!withdrawnByWatermark && !supersededByCache) {
            return WithdrawalAbort(aborted = false)
        }
        val sessionToAbandon = detachActiveSessionLocked(appContext)
        clearCachedUpdateIfVersion(appContext, update.versionCode)
        deleteCachedApk(appContext, update.versionCode)
        apkFile?.delete()
        offerStamps.remove(update.versionCode)
        val promoted = cachedOther?.takeUnless { isWithdrawnByWatermark(cachedOtherStamp, watermark) }
        if (promoted != null) {
            _availableBannerUpdate.value = promoted
            _state.value = UpdateCheckState.Available(promoted)
        } else {
            if (_availableBannerUpdate.value?.versionCode == update.versionCode) {
                _availableBannerUpdate.value = null
            }
            _state.value = UpdateCheckState.UpToDate
        }
        return WithdrawalAbort(aborted = true, abandonedSessionId = sessionToAbandon)
    }

    private fun failOperationFromWorker(
        appContext: Context,
        self: Job?,
        reason: UpdateFailureReason,
        update: VerifiedUpdate,
        apkFile: File?,
        abandonActiveSession: Boolean,
    ) {
        val sessionToAbandon = synchronized(scopeLock) {
            if (activeJob !== self || self?.isActive == false) {
                if (activeJob === self && activeSessionId == -1) {
                    activeInstallUpdate = null
                }
                return@synchronized -1
            }
            if (isUpdateExpired(update, clockMillis())) {
                val id = detachActiveSessionLocked(appContext)
                if (_availableBannerUpdate.value == update) {
                    _availableBannerUpdate.value = null
                }
                clearCachedUpdateIfVersion(appContext, update.versionCode)
                deleteCachedApk(appContext, update.versionCode)
                apkFile?.delete()
                offerStamps.remove(update.versionCode)
                _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                return@synchronized id
            }
            val targetApk = apkFile ?: File(UpdateCleanup.updatesDir(appContext), "${update.versionCode}.apk")
            val withdrawal = abortIfWithdrawnBeforeInstallLocked(appContext, storeFor(appContext), update, targetApk)
            if (withdrawal.aborted) {
                return@synchronized withdrawal.abandonedSessionId
            }
            val id = if (abandonActiveSession) detachActiveSessionLocked(appContext) else -1
            enterInstallFailedLocked(appContext, reason, update)
            if (reason in refetchReasons) {
                apkFile?.delete()
            }
            id
        }
        abandonSessionOutsideLock(appContext, sessionToAbandon)
    }

    private fun abandonSessionOutsideLock(context: Context?, sessionId: Int) {
        val target = context?.let { it.applicationContext ?: it } ?: lastAppContext
        if (sessionId != -1 && target != null) {
            sessionAbandoner(target, sessionId)
        }
    }

    /** Deve ser chamado com [scopeLock] adquirido e nenhuma outra operação ativa. */
    private fun beginDownloadVerifyAndInstallLocked(appContext: Context, update: VerifiedUpdate) {
        if (!downloadActive.compareAndSet(false, true)) return
        // Desanexa qualquer sessão anterior SOB scopeLock antes de publicar Preparing: um callback atrasado
        // da sessão antiga nunca mais pode sobrescrever Preparing(update).
        val previousSessionId = detachActiveSessionLocked(appContext)
        val installToken = activeInstallToken
        _state.value = UpdateCheckState.Preparing(update)
        val job = workScope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                abandonSessionOutsideLock(appContext, previousSessionId)
                coroutineContext.ensureActive()
                val updatesDir = UpdateCleanup.updatesDir(appContext)
                val cachedApk = File(updatesDir, "${update.versionCode}.apk")
                val apkFile = if (cachedApk.isFile && verifyFileSha256(cachedApk, update.sha256)) {
                    cachedApk
                } else {
                    cachedApk.delete()
                    _state.value = UpdateCheckState.Downloading(update, bytesDownloaded = 0L, totalBytes = null)
                    var lastPublishedPercent = -1
                    var lastPublishedAtMs = 0L
                    apkDownloader(
                        updatesDir,
                        update,
                        { progress ->
                            if (self == null || self.isActive) {
                                val nowMs = clockMillis()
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
                            }
                        },
                        { self?.isActive == false },
                    )
                }

                coroutineContext.ensureActive()
                _state.value = UpdateCheckState.Verifying(update)
                if (!verifyFileSha256(apkFile, update.sha256)) {
                    failOperationFromWorker(
                        appContext = appContext,
                        self = self,
                        reason = UpdateFailureReason.INTEGRITY_FAILED,
                        update = update,
                        apkFile = apkFile,
                        abandonActiveSession = false,
                    )
                    return@launch
                }

                val validation = apkValidator(appContext, apkFile, update.versionCode)
                coroutineContext.ensureActive()
                if (validation is ApkValidationResult.Invalid) {
                    failOperationFromWorker(
                        appContext = appContext,
                        self = self,
                        reason = classifyApkValidationFailure(validation.reason),
                        update = update,
                        apkFile = apkFile,
                        abandonActiveSession = false,
                    )
                    return@launch
                }

                if (!canInstallChecker(appContext)) {
                    val sessionToAbandon = synchronized(scopeLock) {
                        if (activeJob !== self || self?.isActive == false) {
                            return@synchronized -1
                        }
                        if (isUpdateExpired(update, clockMillis())) {
                            val id = detachActiveSessionLocked(appContext)
                            if (_availableBannerUpdate.value == update) {
                                _availableBannerUpdate.value = null
                            }
                            clearCachedUpdateIfVersion(appContext, update.versionCode)
                            deleteCachedApk(appContext, update.versionCode)
                            apkFile.delete()
                            offerStamps.remove(update.versionCode)
                            _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                            return@synchronized id
                        }
                        val withdrawal = abortIfWithdrawnBeforeInstallLocked(appContext, storeFor(appContext), update, apkFile)
                        if (withdrawal.aborted) {
                            return@synchronized withdrawal.abandonedSessionId
                        }
                        awaitingPermissionSettingsReturn = false
                        val id = detachActiveSessionLocked(appContext)
                        _state.value = UpdateCheckState.NeedsPermission(update)
                        id
                    }
                    abandonSessionOutsideLock(appContext, sessionToAbandon)
                    return@launch
                }

                coroutineContext.ensureActive()
                var preInstallAbandoned = -1
                val canProceed = synchronized(scopeLock) {
                    if (activeJob !== self || self?.isActive == false || activeInstallToken != installToken) {
                        if (activeJob === self && activeSessionId == -1) {
                            activeInstallUpdate = null
                        }
                        return@synchronized false
                    }
                    if (isUpdateExpired(update, clockMillis())) {
                        preInstallAbandoned = detachActiveSessionLocked(appContext)
                        if (_availableBannerUpdate.value == update) {
                            _availableBannerUpdate.value = null
                        }
                        clearCachedUpdateIfVersion(appContext, update.versionCode)
                        _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                        return@synchronized false
                    }
                    val withdrawal = abortIfWithdrawnBeforeInstallLocked(appContext, storeFor(appContext), update, apkFile)
                    if (withdrawal.aborted) {
                        preInstallAbandoned = withdrawal.abandonedSessionId
                        return@synchronized false
                    }
                    activeInstallUpdate = update
                    activeSessionId = -1
                    true
                }
                abandonSessionOutsideLock(appContext, preInstallAbandoned)
                if (!canProceed) return@launch
                apkInstaller(
                    appContext,
                    apkFile,
                    update.versionCode,
                    previousSessionId,
                ) { sessionId ->
                    val accepted = synchronized(scopeLock) {
                        if (activeJob === self && self?.isActive != false && activeInstallToken == installToken) {
                            activeSessionId = sessionId
                            syntheticTestSessionId = -1
                            activeInstallUpdate = update
                            // commit() síncrono em thread IO antes de session.commit(): SharedPrefsUpdateCheckStore
                            // usa apenas STORE_LOCK (lock folha), então não há inversão de lock.
                            runCatching {
                                storeFor(appContext)?.writeActiveInstallSession(sessionId, update)
                            }
                            true
                        } else {
                            if (activeJob === self && activeSessionId == -1) {
                                activeInstallUpdate = null
                            }
                            false
                        }
                    }
                    if (!accepted) {
                        abandonSessionOutsideLock(appContext, sessionId)
                        throw CancellationException("Install session superseded before commit")
                    }
                }
                synchronized(scopeLock) {
                    if (activeJob === self && activeInstallToken == installToken && _state.value is UpdateCheckState.Verifying) {
                        _state.value = UpdateCheckState.AwaitingConfirmation(update)
                    }
                }
            } catch (cancelled: CancellationException) {
                val sessionToAbandon = synchronized(scopeLock) {
                    if (activeJob === self) detachActiveSessionLocked(appContext) else -1
                }
                abandonSessionOutsideLock(appContext, sessionToAbandon)
                throw cancelled
            } catch (downloadError: UpdateDownloadException) {
                val cancelled = downloadError.failure == UpdateDownloadFailure.CANCELLED || !coroutineContext.isActive
                if (cancelled) {
                    val sessionToAbandon = synchronized(scopeLock) {
                        if (activeJob === self) detachActiveSessionLocked(appContext) else -1
                    }
                    abandonSessionOutsideLock(appContext, sessionToAbandon)
                    throw CancellationException("Download cancelled").apply { initCause(downloadError) }
                }
                failOperationFromWorker(
                    appContext = appContext,
                    self = self,
                    reason = classifyDownloadFailure(downloadError),
                    update = update,
                    apkFile = null,
                    abandonActiveSession = false,
                )
            } catch (error: Exception) {
                val cancelled = !coroutineContext.isActive
                if (cancelled) {
                    val sessionToAbandon = synchronized(scopeLock) {
                        if (activeJob === self) detachActiveSessionLocked(appContext) else -1
                    }
                    abandonSessionOutsideLock(appContext, sessionToAbandon)
                    throw CancellationException("Update cancelled").apply { initCause(error) }
                }
                failOperationFromWorker(
                    appContext = appContext,
                    self = self,
                    reason = classifyInstallException(error),
                    update = update,
                    apkFile = null,
                    abandonActiveSession = true,
                )
            } finally {
                synchronized(scopeLock) {
                    if (activeJob === self) {
                        downloadActive.set(false)
                        activeJob = null
                        if (activeSessionId == -1) {
                            activeInstallUpdate = null
                        }
                        if (isBusyState(_state.value)) {
                            _state.value = UpdateCheckState.Available(update)
                        }
                    }
                }
            }
        }
        activeJob = job
        job.start()
    }

    /**
     * Evento do instalador do sistema. Confere a sessão e escreve o estado sob [scopeLock] (K3c): a retirada de uma oferta abandona a
     * sessão e põe a tela em "atualizado" sob a mesma trava, e um evento atrasado que já tinha passado da conferência escrevia
     * `InstallFailed`/`AwaitingConfirmation` da versão retirada por cima. Com a trava, ou ele vê a sessão abandonada (`-1`) e some, ou
     * aplica antes da retirada e a retirada vem depois.
     */
    private fun handleInstallEvent(event: InstallCallbackEvent) {
        if (!selfUpdateEnabled()) return
        val expiredSessionToAbandon = synchronized(scopeLock) { handleInstallEventLocked(event) }
        abandonSessionOutsideLock(lastAppContext, expiredSessionToAbandon)
    }

    private fun handleInstallEventLocked(event: InstallCallbackEvent): Int {
        if (event.sessionId == -1) return -1
        var expectedSession = activeSessionId
        var update = activeInstallUpdate
            ?: (_state.value as? UpdateCheckState.AwaitingConfirmation)?.update
        var rehydrated = false

        // Reidrata sessão persistida apenas quando nenhuma operação está em curso
        // (ex.: após Process Death durante o diálogo do PackageInstaller).
        if (expectedSession == -1 && !isOperationRunningLocked()) {
            val persisted = runCatching { storeFor(lastAppContext)?.readActiveInstallSession() }.getOrNull()
            if (persisted != null && persisted.sessionId == event.sessionId) {
                expectedSession = persisted.sessionId
                update = persisted.update
                activeSessionId = persisted.sessionId
                syntheticTestSessionId = -1
                activeInstallUpdate = persisted.update
                rehydrated = true
            }
        }
        if (expectedSession == -1 || event.sessionId != expectedSession) {
            return -1
        }
        val resolvedUpdate = update ?: return -1

        when (event) {
            is InstallCallbackEvent.PendingUserAction -> {
                if (isUpdateExpired(resolvedUpdate, clockMillis())) {
                    val abandoned = detachActiveSessionLocked(lastAppContext)
                    if (_availableBannerUpdate.value == resolvedUpdate) {
                        _availableBannerUpdate.value = null
                    }
                    clearCachedUpdateIfVersion(lastAppContext, resolvedUpdate.versionCode)
                    _state.value = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
                    return abandoned
                }
                synchronized(confirmLock) {
                    pendingConfirmIntent = event.confirmIntent?.let { Intent(it) }
                    pendingConfirmForResume = event.confirmIntent != null &&
                        (!isPanelResumed || !event.launchedFromReceiver)
                }
                _state.value = UpdateCheckState.AwaitingConfirmation(resolvedUpdate)
            }
            is InstallCallbackEvent.Succeeded -> {
                detachActiveSessionLocked(lastAppContext)
                _availableBannerUpdate.value = null
                clearCachedUpdate(lastAppContext)
                lastAppContext?.let { UpdateNotification(it).clear() }
                _state.value = UpdateCheckState.Installed(resolvedUpdate)
            }
            is InstallCallbackEvent.Failed -> {
                detachActiveSessionLocked(lastAppContext)
                // Só suprime erro de versão já instalada quando veio de reidratação pós-Process Death;
                // com sessão ativa em memória, sempre sai de AwaitingConfirmation para InstallFailed.
                if (rehydrated && resolvedUpdate.versionCode <= installedVersionCodeProvider()) {
                    return -1
                }
                enterInstallFailedLocked(lastAppContext, event.reason, resolvedUpdate)
            }
        }
        return -1
    }

    /** Costura de teste: segura a trava da tela, como a retirada de uma oferta em andamento. */
    internal fun <T> withScopeLockForTest(block: () -> T): T = synchronized(scopeLock) { block() }

    /** Costura de teste: informa se a thread atual retém [scopeLock]. */
    internal fun holdsScopeLockForTest(): Boolean = Thread.holdsLock(scopeLock)

    /** Costura de teste: informa qual atualização está marcada como instalação ativa sob [scopeLock]. */
    internal fun activeInstallUpdateForTest(): VerifiedUpdate? = synchronized(scopeLock) {
        activeInstallUpdate
    }

    /** Costura de teste: cancela [activeJob] mantendo ponteiros, reproduzindo cancelamento antes do `finally`. */
    internal fun cancelActiveJobForTest() {
        synchronized(scopeLock) {
            activeJob?.cancel()
        }
    }

    /**
     * Costura de teste: aguarda até que todas as corrotinas em voo no [workScope] atual (inclusive
     * o que roda fora de [scopeLock], como [clearWithdrawnNotice]) e os ponteiros [activeJob],
     * [startupJob] e [downloadActive] fiquem ociosos. Chamar fora de [scopeLock].
     */
    internal fun awaitIdleForTest(timeoutMs: Long = 5_000L) {
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        check(!Thread.holdsLock(scopeLock)) { "awaitIdleForTest must not be called while holding scopeLock" }
        val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val startedNanos = System.nanoTime()
        while (true) {
            val snapshot = synchronized(scopeLock) {
                val children = workScope.coroutineContext[Job]?.children?.toList().orEmpty()
                val tracked = listOfNotNull(activeJob, startupJob)
                IdleSnapshot(
                    pendingJobs = (children + tracked).distinct().filter { !it.isCompleted },
                    hasActiveJob = activeJob != null,
                    hasStartupJob = startupJob != null,
                    isDownloadActive = downloadActive.get(),
                    state = _state.value,
                )
            }
            if (snapshot.pendingJobs.isEmpty() && !snapshot.isBusy()) return
            val remainingNanos = timeoutNanos - (System.nanoTime() - startedNanos)
            if (remainingNanos <= 0L) {
                throw AssertionError(snapshot.timeoutMessage(timeoutMs))
            }
            if (snapshot.pendingJobs.isNotEmpty()) {
                val latch = CountDownLatch(snapshot.pendingJobs.size)
                val handles = ArrayList<DisposableHandle>(snapshot.pendingJobs.size)
                try {
                    for (job in snapshot.pendingJobs) {
                        handles.add(job.invokeOnCompletion { latch.countDown() })
                    }
                    val completed = latch.await(remainingNanos, TimeUnit.NANOSECONDS)
                    if (!completed) {
                        throw AssertionError(snapshot.timeoutMessage(timeoutMs))
                    }
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw AssertionError("Espera por UpdateRuntime interrompida", interrupted)
                } finally {
                    handles.forEach { it.dispose() }
                }
            } else {
                if (Thread.currentThread().isInterrupted) {
                    throw AssertionError("Espera por UpdateRuntime interrompida")
                }
                LockSupport.parkNanos(remainingNanos.coerceAtMost(1_000_000L))
            }
        }
    }

    private data class IdleSnapshot(
        val pendingJobs: List<Job>,
        val hasActiveJob: Boolean,
        val hasStartupJob: Boolean,
        val isDownloadActive: Boolean,
        val state: UpdateCheckState,
    ) {
        fun isBusy(): Boolean = hasActiveJob || hasStartupJob || isDownloadActive

        fun timeoutMessage(timeoutMs: Long): String =
            "UpdateRuntime ainda tinha trabalho em voo após $timeoutMs ms " +
                "(jobs=${pendingJobs.size}, active=$hasActiveJob, startup=$hasStartupJob, " +
                "download=$isDownloadActive, state=$state)"
    }

    internal fun resetForTest() {
        synchronized(scopeLock) {
            activeJob?.cancel()
            activeJob = null
            downloadActive.set(false)
            startupJob?.cancel()
            startupJob = null
            awaitingPermissionSettingsReturn = false
            activeInstallToken = 0L
            offerStamps.clear()
            workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
        synchronized(confirmLock) {
            isPanelResumed = false
            pendingConfirmIntent = null
            pendingConfirmForResume = false
        }
        startupCleanupDone.set(false)
        lastAppContext = null
        activeSessionId = -1
        syntheticTestSessionId = -1
        activeInstallUpdate = null
        selfUpdateEnabled = { BuildConfig.SELF_UPDATE_ENABLED }
        configProvider = ::configuredOrNull
        manifestFetcher = null
        manifestReader = null
        apkDownloader = ::defaultDownloadApk
        apkValidator = ::defaultValidateApk
        canInstallChecker = UpdateInstaller::canRequestPackageInstalls
        permissionSettingsOpener = UpdateInstaller::openUnknownSourcesSettings
        sessionAbandoner = UpdateInstaller::abandonSession
        sessionInfoChecker = defaultSessionInfoChecker
        apkInstaller = ::defaultInstallApk
        clockMillis = System::currentTimeMillis
        elapsedClock = SystemClock::elapsedRealtime
        installedVersionCodeProvider = { BuildConfig.VERSION_CODE }
        _availableBannerUpdate.value = null
        _state.value = initialStateFromBuildConfig()
        UpdateBackgroundCheck.resetForTest()
        UpdateInstaller.setEventListener(::handleInstallEvent)
    }

    internal fun setAwaitingInstallForTest(update: VerifiedUpdate, sessionId: Int) {
        syntheticTestSessionId = if (sessionId >= 0) sessionId else -1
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

    /** Janela máxima para retomar a instalação ao voltar dos Ajustes após Process Death. */
    internal const val PERMISSION_RETURN_TIMEOUT_MS: Long = 10L * 60L * 1_000L

    internal fun setInstallFailedForTest(reason: UpdateFailureReason, update: VerifiedUpdate) {
        _state.value = UpdateCheckState.InstallFailed(reason, update)
    }
}

/**
 * Roda faxina + checagem automática (1 h, silenciosa e só se configurado) ao entrar na tela inicial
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
            rawState.value?.takeUnless { isUpdateExpired(it, UpdateRuntime.clockMillis()) }
        }
    }
}

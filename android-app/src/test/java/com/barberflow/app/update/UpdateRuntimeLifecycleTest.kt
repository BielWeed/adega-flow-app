package com.barberflow.app.update

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateRuntimeLifecycleTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val store: SharedPrefsUpdateCheckStore get() = SharedPrefsUpdateCheckStore(app)
    private val nowMs = 1_800_000_000_000L
    private lateinit var testConfig: UpdateConfiguration

    @Before
    fun setUp() {
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        testConfig = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded),
        )
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.canInstallChecker = { true }
        UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
    }

    @After
    fun tearDown() {
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun writeApk(versionCode: Int, bytes: ByteArray = byteArrayOf(0x50, 0x4B, 0x03, 0x04, versionCode.toByte())): VerifiedUpdate {
        val dir = UpdateCleanup.updatesDir(app).apply { mkdirs() }
        File(dir, "$versionCode.apk").writeBytes(bytes)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).toLowerHex()
        return VerifiedUpdate(
            versionCode = versionCode,
            versionName = "0.$versionCode.0",
            downloadUrl = "https://updates.example.test/v$versionCode.apk",
            sha256 = sha,
            expiresAt = nowMs + 86_400_000L,
        )
    }

    private fun awaitState(predicate: (UpdateCheckState) -> Boolean): UpdateCheckState {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val current = UpdateRuntime.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        return UpdateRuntime.state.value
    }

    @Test(timeout = 30_000)
    fun `late callback from old session does not overwrite Preparing for newer update`() {
        val v6 = writeApk(6)
        val v7 = writeApk(7)
        val abandonEntered = CountDownLatch(1)
        val releaseAbandon = CountDownLatch(1)
        val abandoned = mutableListOf<Int>()

        UpdateRuntime.sessionAbandoner = { _, id ->
            abandoned += id
            abandonEntered.countDown()
            assertTrue(releaseAbandon.await(5, TimeUnit.SECONDS))
        }
        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated ->
            onCreated(70)
            70
        }

        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 10)
        UpdateRuntime.startUpdate(app, v7)
        assertTrue(abandonEntered.await(5, TimeUnit.SECONDS))
        assertEquals(UpdateCheckState.Preparing(v7), UpdateRuntime.state.value)

        // Callback atrasado da sessão 10 chega antes de abandonActiveSession terminar na corrotina IO.
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(10, UpdateFailureReason.INSTALL_CANCELLED))
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Succeeded(10))
        assertEquals(
            "callback atrasado da sessão antiga não pode sobrescrever Preparing(v7)",
            UpdateCheckState.Preparing(v7),
            UpdateRuntime.state.value,
        )

        releaseAbandon.countDown()
        assertEquals(UpdateCheckState.AwaitingConfirmation(v7), awaitState { it is UpdateCheckState.AwaitingConfirmation })
        assertEquals(listOf(10), abandoned)
    }

    @Test(timeout = 30_000)
    fun `persisted active install session survives process death for receiver failure event`() {
        val v6 = writeApk(6)
        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated ->
            onCreated(42)
            42
        }

        UpdateRuntime.startUpdate(app, v6)
        assertEquals(UpdateCheckState.AwaitingConfirmation(v6), awaitState { it is UpdateCheckState.AwaitingConfirmation })
        assertEquals(42, store.readActiveInstallSession()?.sessionId)

        // Simula morte do processo (memória RAM e lastAppContext zerados; SharedPreferences preservado).
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.clockMillis = { nowMs }

        val failureBroadcast = Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_STORAGE)
            putExtra(PackageInstaller.EXTRA_SESSION_ID, 42)
        }
        UpdateInstallReceiver().onReceive(app, failureBroadcast)

        assertEquals(
            UpdateCheckState.InstallFailed(UpdateFailureReason.STORAGE_FULL, v6),
            UpdateRuntime.state.value,
        )
        assertNull("sessão persistida deve ser limpa após falha terminal", store.readActiveInstallSession())
    }

    @Test(timeout = 30_000)
    fun `persisted active install session rehydrates BAL-blocked confirmation after process death`() {
        val v6 = writeApk(6)
        assertTrue(store.writeActiveInstallSession(55, v6))

        val balBlockedContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                throw SecurityException("BAL blocked")
            }
        }
        val pendingBroadcast = Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(PackageInstaller.EXTRA_SESSION_ID, 55)
            putExtra(Intent.EXTRA_INTENT, Intent("android.content.pm.action.CONFIRM_INSTALL"))
        }

        UpdateInstallReceiver().onReceive(balBlockedContext, pendingBroadcast)
        assertEquals(UpdateCheckState.AwaitingConfirmation(v6), UpdateRuntime.state.value)

        // Sessão 55 é sintética no disco (não existe no ShadowPackageInstaller).
        UpdateRuntime.sessionInfoChecker = { _, id -> id == 55 }
        UpdateRuntime.onResumeInUpdatePanel(app)
        val launched = shadowOf(app).nextStartedActivity
        assertNotNull("ON_RESUME deve abrir o diálogo guardado após reidratação", launched)
        assertEquals("android.content.pm.action.CONFIRM_INSTALL", launched.action)
    }

    @Test(timeout = 30_000)
    fun `onResumeInUpdatePanel does not hold scopeLock while calling startActivity`() {
        val v6 = writeApk(6)
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 66)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(
                sessionId = 66,
                confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL"),
                launchedFromReceiver = false,
            ),
        )
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val slowActivityContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                startEntered.countDown()
                assertTrue(releaseStart.await(5, TimeUnit.SECONDS))
            }
        }

        val resumeThread = Thread { UpdateRuntime.onResumeInUpdatePanel(slowActivityContext) }.apply { start() }
        assertTrue(startEntered.await(5, TimeUnit.SECONDS))

        // Se scopeLock estivesse segurado durante startActivity, esta thread ficaria bloqueada até releaseStart.
        val acquiredScopeLock = AtomicBoolean(false)
        val lockProbe = Thread {
            UpdateRuntime.withScopeLockForTest { acquiredScopeLock.set(true) }
        }.apply { start() }
        lockProbe.join(1_500L)
        assertTrue("scopeLock não pode ficar preso durante startActivity", acquiredScopeLock.get())

        releaseStart.countDown()
        resumeThread.join(5_000L)
    }

    @Test(timeout = 30_000)
    fun `superseded apkInstaller callback throws CancellationException and does not persist stale session`() {
        val v6 = writeApk(6)
        val installerEntered = CountDownLatch(1)
        val releaseInstaller = CountDownLatch(1)
        val cancellationObserved = AtomicBoolean(false)
        val callbackCalled = AtomicInteger(0)

        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated ->
            installerEntered.countDown()
            assertTrue(releaseInstaller.await(5, TimeUnit.SECONDS))
            callbackCalled.incrementAndGet()
            try {
                onCreated(99)
                99
            } catch (cancelled: CancellationException) {
                cancellationObserved.set(true)
                throw cancelled
            }
        }

        UpdateRuntime.startUpdate(app, v6)
        assertTrue(installerEntered.await(5, TimeUnit.SECONDS))

        // Uma nova checagem ou retirada invalida o installToken antes de onCreated rodar.
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }

        releaseInstaller.countDown()
        val deadline = System.currentTimeMillis() + 5_000L
        while (callbackCalled.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        Thread.sleep(100)

        assertTrue("onCreated superado deve lançar CancellationException", cancellationObserved.get())
        assertNull("sessão superada não pode ser persistida", store.readActiveInstallSession())
    }

    @Test(timeout = 30_000)
    fun `store rejects corrupted active install session entries`() {
        val prefs = app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SESSION_ID, 12)
            .putInt(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_VERSION_CODE, 6)
            .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_VERSION_NAME, "0.6.0")
            .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_DOWNLOAD_URL, "http://insecure.example/v6.apk")
            .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SHA256, "a".repeat(64))
            .putLong(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_EXPIRES_AT, nowMs + 10_000L)
            .commit()

        assertNull("URL insegura deve ser recusada", store.readActiveInstallSession())
        store.clearActiveInstallSession()
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SESSION_ID))
    }

    @Test(timeout = 30_000)
    fun `late event during Preparing does not rehydrate stale persisted session`() {
        val v6 = writeApk(6)
        val v7 = writeApk(7)
        val downloadEntered = CountDownLatch(1)
        val releaseDownload = CountDownLatch(1)
        val installDir = UpdateCleanup.updatesDir(app)
        val v7File = File(installDir, "7.apk").apply { delete() }

        UpdateRuntime.apkDownloader = { dir, target, _, _ ->
            downloadEntered.countDown()
            assertTrue(releaseDownload.await(5, TimeUnit.SECONDS))
            dir.mkdirs()
            writeApk(target.versionCode)
            File(dir, "${target.versionCode}.apk")
        }
        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated ->
            onCreated(77)
            77
        }

        UpdateRuntime.startUpdate(app, v7)
        assertTrue(downloadEntered.await(5, TimeUnit.SECONDS))
        assertTrue(
            "esperava estado ocupado (Preparing/Downloading), veio ${UpdateRuntime.state.value}",
            UpdateRuntime.state.value is UpdateCheckState.Preparing ||
                UpdateRuntime.state.value is UpdateCheckState.Downloading,
        )

        // Simula sessão antiga 10 (v6) ainda presente em disco durante a operação de v7.
        assertTrue(store.writeActiveInstallSession(10, v6))

        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(10, UpdateFailureReason.INSTALL_CANCELLED))
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Succeeded(10))
        assertTrue(
            "evento atrasado não pode reidratar sessão antiga durante operação em curso",
            UpdateRuntime.state.value is UpdateCheckState.Preparing ||
                UpdateRuntime.state.value is UpdateCheckState.Downloading,
        )

        releaseDownload.countDown()
        assertEquals(UpdateCheckState.AwaitingConfirmation(v7), awaitState { it is UpdateCheckState.AwaitingConfirmation })
        assertFalse(v7File.length() == 0L)
    }

    @Test(timeout = 30_000)
    fun `clearActiveInstallSession removes orphan keys even without session id or version code`() {
        val prefs = app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(
            prefs.edit()
                .clear()
                .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_DOWNLOAD_URL, "https://updates.example.test/v6.apk")
                .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SHA256, "a".repeat(64))
                .commit(),
        )
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SESSION_ID))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_VERSION_CODE))

        store.clearActiveInstallSession()

        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_DOWNLOAD_URL))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SHA256))
    }

    @Test(timeout = 30_000)
    fun `already installed version skips Failed only when rehydrated after process death`() {
        val v6 = writeApk(6)
        UpdateRuntime.installedVersionCodeProvider = { 64 }

        // 1) Reidratado após Process Death: limpa a sessão persistida e não exibe erro de versão já instalada.
        assertTrue(store.writeActiveInstallSession(81, v6))
        val rehydratedFailure = Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
            putExtra(PackageInstaller.EXTRA_SESSION_ID, 81)
        }
        UpdateInstallReceiver().onReceive(app, rehydratedFailure)
        assertNull(store.readActiveInstallSession())
        assertFalse(UpdateRuntime.state.value is UpdateCheckState.InstallFailed)

        // 2) Sessão ativa em memória (sem reidratação): sempre transiciona de AwaitingConfirmation para InstallFailed.
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 82)
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(82, UpdateFailureReason.INSTALL_CANCELLED))
        assertEquals(
            UpdateCheckState.InstallFailed(UpdateFailureReason.INSTALL_CANCELLED, v6),
            UpdateRuntime.state.value,
        )
    }

    @Test(timeout = 30_000)
    fun `clearInheritedUpdaterIfDisabled removes active install session keys only when disabled`() {
        val v6 = writeApk(6)
        val prefs = app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
        val allSessionKeys = listOf(
            SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SESSION_ID,
            SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_VERSION_CODE,
            SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_VERSION_NAME,
            SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_DOWNLOAD_URL,
            SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SHA256,
            SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_EXPIRES_AT,
        )

        assertTrue(store.writeActiveInstallSession(31, v6))
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.clearInheritedUpdaterIfDisabled(app)
        assertEquals(31, store.readActiveInstallSession()?.sessionId)

        UpdateRuntime.selfUpdateEnabled = { false }
        UpdateRuntime.clearInheritedUpdaterIfDisabled(app)
        assertNull(store.readActiveInstallSession())
        for (key in allSessionKeys) {
            assertFalse("chave $key deve ser removida quando o atualizador próprio está desligado", prefs.contains(key))
        }

        // Chaves órfãs (sem session_id nem version_code) também são removidas.
        assertTrue(
            prefs.edit()
                .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_VERSION_NAME, "0.6.0")
                .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_DOWNLOAD_URL, "https://updates.example.test/v6.apk")
                .putString(SharedPrefsUpdateCheckStore.KEY_ACTIVE_INSTALL_SHA256, "a".repeat(64))
                .commit(),
        )
        UpdateRuntime.clearInheritedUpdaterIfDisabled(app)
        for (key in allSessionKeys) {
            assertFalse("chave órfã $key deve ser removida", prefs.contains(key))
        }
    }

    @Test(timeout = 30_000)
    fun `withdrawing rehydrated Available update after process death detaches and abandons active session`() {
        val v6 = writeApk(6)
        val apkFile = File(UpdateCleanup.updatesDir(app), "6.apk")
        assertTrue(apkFile.isFile)
        val sessionId = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = mutableListOf<Int>()
        val heldScopeLockDuringAbandon = AtomicBoolean(false)

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionId, v6))

        // Simula Process Death: RAM zerada, disco mantém cache e sessão viva no PackageInstaller.
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id ->
            heldScopeLockDuringAbandon.set(UpdateRuntime.holdsScopeLockForTest())
            abandoned += id
        }

        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertEquals(v6, UpdateRuntime.availableBannerUpdate.value)
        assertEquals(sessionId, store.readActiveInstallSession()?.sessionId)

        // Leitura mais velha que o manifesto da oferta não retira nem abandona a sessão reidratada.
        assertFalse(UpdateRuntime.publishBackgroundNoUpdate(app, readingIssuedAt = 1_000L))
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertEquals(sessionId, store.readActiveInstallSession()?.sessionId)
        assertTrue(abandoned.isEmpty())

        // Retirada provada do canal: limpa cache, APK, sessão persistida e abandona a sessão fora de scopeLock.
        assertTrue(UpdateRuntime.publishBackgroundNoUpdate(app, readingIssuedAt = 3_000L))
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertNull(store.readCachedUpdate())
        assertNull(store.readActiveInstallSession())
        assertFalse(apkFile.exists())
        assertEquals(listOf(sessionId), abandoned)
        assertFalse("abandonSession não pode rodar segurando scopeLock", heldScopeLockDuringAbandon.get())

        // Evento atrasado da sessão retirada não reidrata nem sobrescreve UpToDate.
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(sessionId, UpdateFailureReason.INSTALL_CANCELLED))
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
    }

    @Test(timeout = 30_000)
    fun `withdrawing non-refetch InstallFailed abandons rehydrated session outside scopeLock`() {
        val v6 = writeApk(6)
        val sessionFailed = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = mutableListOf<Int>()
        val heldScopeLockDuringAbandon = AtomicBoolean(false)

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionFailed, v6))
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id ->
            heldScopeLockDuringAbandon.set(UpdateRuntime.holdsScopeLockForTest())
            abandoned += id
        }
        UpdateRuntime.ensureStartupCleanup(app)
        UpdateRuntime.setInstallFailedForTest(UpdateFailureReason.INSTALL_CANCELLED, v6)

        assertTrue(UpdateRuntime.publishBackgroundNoUpdate(app, readingIssuedAt = 3_000L))
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(store.readActiveInstallSession())
        assertEquals(listOf(sessionFailed), abandoned)
        assertFalse("abandonSession em InstallFailed não pode segurar scopeLock", heldScopeLockDuringAbandon.get())
    }

    @Test(timeout = 30_000)
    fun `withdrawing Available v6 abandons rehydrated session for different version when proven withdrawn`() {
        val v6 = writeApk(6)
        val v7 = writeApk(7)
        val sessionV7 = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = mutableListOf<Int>()
        val heldScopeLockDuringAbandon = AtomicBoolean(false)

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        store.writeLastNotifiedVersionCode(7, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionV7, v7))
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id ->
            heldScopeLockDuringAbandon.set(UpdateRuntime.holdsScopeLockForTest())
            abandoned += id
        }
        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)

        assertTrue(UpdateRuntime.publishBackgroundNoUpdate(app, readingIssuedAt = 3_000L))
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(store.readActiveInstallSession())
        assertEquals(listOf(sessionV7), abandoned)
        assertFalse("abandonSession para v7 retirada não pode segurar scopeLock", heldScopeLockDuringAbandon.get())
    }

    @Test(timeout = 30_000)
    fun `withdrawing Available v6 does not abandon rehydrated session for different version without proof`() {
        val v6 = writeApk(6)
        val v7 = writeApk(7)
        val sessionV7 = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = mutableListOf<Int>()
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionV7, v7))

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id -> abandoned += id }

        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)

        // v6 sai do canal, mas a sessão reidratada é de v7 sem carimbo conhecido: não deve ser abandonada.
        assertTrue(UpdateRuntime.publishBackgroundNoUpdate(app, readingIssuedAt = 3_000L))
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertEquals(sessionV7, store.readActiveInstallSession()?.sessionId)
        assertTrue(abandoned.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `hydrateActiveInstallSession discards persisted session withdrawn by watermark using cached offer stamp`() {
        val v6 = writeApk(6)
        val apkFile = File(UpdateCleanup.updatesDir(app), "6.apk")
        val sessionId = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        assertTrue(store.writeActiveInstallSession(sessionId, v6))

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }

        val stateBeforeStartup = UpdateRuntime.state.value
        UpdateRuntime.ensureStartupCleanup(app)

        assertNull("sessão retirada por marca d'água deve ser limpa no boot", store.readActiveInstallSession())
        assertNull("cache retirado por marca d'água deve ser limpo no boot", store.readCachedUpdate())
        assertFalse("APK retirado deve sair no boot", apkFile.exists())
        assertEquals(stateBeforeStartup, UpdateRuntime.state.value)

        // Evento atrasado da sessão descartada não pode reidratar nem alterar o estado.
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(sessionId, UpdateFailureReason.INSTALL_CANCELLED))
        assertEquals(stateBeforeStartup, UpdateRuntime.state.value)
        assertNull(store.readActiveInstallSession())
    }

    @Test(timeout = 30_000)
    fun `hydrateActiveInstallSession discards persisted session withdrawn by watermark using notice stamp`() {
        val v6 = writeApk(6)
        val sessionId = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        store.writeLastNotifiedVersionCode(6, manifestIssuedAt = 2_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        assertTrue(store.writeActiveInstallSession(sessionId, v6))

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }

        val stateBeforeStartup = UpdateRuntime.state.value
        UpdateRuntime.ensureStartupCleanup(app)

        assertNull("sessão retirada por marca d'água via aviso deve ser limpa no boot", store.readActiveInstallSession())
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(sessionId, UpdateFailureReason.INSTALL_CANCELLED))
        assertEquals(stateBeforeStartup, UpdateRuntime.state.value)
    }

    @Test(timeout = 30_000)
    fun `newer offer v7 detaches rehydrated session for v6 on Available state outside scopeLock`() {
        val v6 = writeApk(6)
        val v7 = writeApk(7)
        val sessionV6 = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = mutableListOf<Int>()
        val heldScopeLockDuringAbandon = AtomicBoolean(false)

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionV6, v6))

        // Simula Process Death: _state volta para Available(v6) com sessão ativa reidratada para v6.
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id ->
            heldScopeLockDuringAbandon.set(UpdateRuntime.holdsScopeLockForTest())
            abandoned += id
        }

        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertEquals(sessionV6, store.readActiveInstallSession()?.sessionId)

        // Chegada de v7 desanexa e abandona a sessão antiga de v6 fora de scopeLock.
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 3_000L))
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        assertEquals(v7, UpdateRuntime.availableBannerUpdate.value)
        assertNull("sessão antiga de v6 deve ser removida do disco", store.readActiveInstallSession())
        assertEquals(listOf(sessionV6), abandoned)
        assertFalse("abandonSession não pode rodar segurando scopeLock", heldScopeLockDuringAbandon.get())

        // Eventos atrasados de v6 não podem sequestrar Available(v7).
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(
                sessionId = sessionV6,
                confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL"),
                launchedFromReceiver = false,
            ),
        )
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Failed(sessionV6, UpdateFailureReason.INSTALL_CANCELLED))
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        UpdateInstaller.dispatchInstallEvent(InstallCallbackEvent.Succeeded(sessionV6))
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
    }

    @Test(timeout = 30_000)
    fun `rereading cached v6 does not detach unstamped rehydrated session for v7`() {
        val v6 = writeApk(6)
        val v7 = writeApk(7)
        val sessionV7 = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = mutableListOf<Int>()

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionV7, v7))

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id -> abandoned += id }

        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertEquals(sessionV7, store.readActiveInstallSession()?.sessionId)

        // Reler o mesmo v6 (stamp 2_000L) com sessão reidratada de v7 sem carimbo próprio (0L) não pode abandoná-la.
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, manifestIssuedAt = 2_000L))
        assertEquals(sessionV7, store.readActiveInstallSession()?.sessionId)
        assertTrue("não deve abandonar sessão v7 sem prova contra ela", abandoned.isEmpty())
    }
}

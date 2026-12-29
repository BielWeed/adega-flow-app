package com.barberflow.app.update

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationClockStore
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.PendingClockJump
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.messaging.StoppedWithoutWarning
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateActivation0453Test {
    @get:Rule val temporary = TemporaryFolder()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private val store: SharedPrefsUpdateCheckStore
        get() = SharedPrefsUpdateCheckStore(app)

    private val prefs: SharedPreferences
        get() = app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)

    private val notifications: NotificationManager
        get() = app.getSystemService(NotificationManager::class.java)

    private val baseNowMs = 1_800_000_000_000L
    private var nowMs = baseNowMs
    private var elapsedMs = 10_000L
    private var bootCount = 7
    private lateinit var testConfig: UpdateConfiguration
    private lateinit var defaultBootProvider: (Context) -> Int

    @Before
    fun setUp() {
        defaultBootProvider = StoppedWithoutWarning.bootCountProvider
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        testConfig = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded),
        )
        nowMs = baseNowMs
        elapsedMs = 10_000L
        bootCount = 7
        resetUpdateEnv()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        prefs.edit().clear().commit()
        notifications.cancel(UpdateNotification.NOTIFICATION_ID)
        StoppedWithoutWarning.bootCountProvider = defaultBootProvider
        val shadowApp = shadowOf(app)
        while (shadowApp.nextStartedActivity != null) {
            // drena intents pendentes
        }
    }

    private fun resetUpdateEnv() {
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        prefs.edit().clear().commit()
        notifications.cancel(UpdateNotification.NOTIFICATION_ID)
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.elapsedClock = { elapsedMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.canInstallChecker = { true }
        UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
        StoppedWithoutWarning.bootCountProvider = { bootCount }
    }

    private fun sampleUpdate(
        versionCode: Int,
        expiresAt: Long = nowMs + 86_400_000L,
    ): Pair<File, VerifiedUpdate> {
        val bytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, versionCode.toByte())
        val dir = UpdateCleanup.updatesDir(app).apply { mkdirs() }
        val apk = File(dir, "$versionCode.apk").apply { writeBytes(bytes) }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).toLowerHex()
        val update = VerifiedUpdate(
            versionCode = versionCode,
            versionName = "0.5.$versionCode",
            downloadUrl = "https://updates.example.test/v$versionCode.apk",
            sha256 = sha,
            expiresAt = expiresAt,
        )
        return apk to update
    }

    private fun trayNotice() = shadowOf(notifications).getNotification(UpdateNotification.NOTIFICATION_ID)

    // ---------- 1. clearIfWithdrawn K5 e rechecagem sob scopeLock ----------

    @Test
    fun `clearIfWithdrawn refuses reading below max_manifest_issued_at and clears when equal or above`() {
        val (_, v6) = sampleUpdate(6)
        val notifier = UpdateNotification(app)
        assertTrue(notifier.notifyIfNew(v6, installedVersionCode = 5, manifestIssuedAt = 2_000L))
        assertNotNull(trayNotice())
        assertTrue(store.admitManifestIssuedAt(3_000L))

        assertFalse("leitura abaixo da marca K5 (2500 < 3000) não limpa", notifier.clearIfWithdrawn(5, 2_500L))
        assertNotNull(trayNotice())
        assertFalse(store.isNotificationCleared())

        assertTrue("leitura igual à marca K5 (3000 == 3000) limpa", notifier.clearIfWithdrawn(5, 3_000L))
        assertNull(trayNotice())
        assertTrue(store.isNotificationCleared())

        assertFalse("idempotente quando já limpo", notifier.clearIfWithdrawn(5, 4_000L))
    }

    @Test(timeout = 30_000)
    fun `executeStartupTasks rechecks admitReading under scopeLock before clearing notice`() = runBlocking {
        val (_, v6) = sampleUpdate(6)
        assertTrue(UpdateNotification(app).notifyIfNew(v6, installedVersionCode = 5, manifestIssuedAt = 1_000L))
        assertNotNull(trayNotice())

        val startupFetched = AtomicBoolean(false)
        val raceTriggered = AtomicBoolean(false)
        val raceError = AtomicReference<Throwable?>(null)
        val installedVersionCallsAfterRace = AtomicInteger(0)

        UpdateRuntime.manifestReader = {
            startupFetched.set(true)
            ManifestReading(update = null, issuedAt = 1_500L)
        }
        UpdateRuntime.installedVersionCodeProvider = {
            if (raceTriggered.get()) {
                installedVersionCallsAfterRace.incrementAndGet()
            }
            5
        }
        UpdateRuntime.clockMillis = {
            if (startupFetched.get() && raceTriggered.compareAndSet(false, true)) {
                val concurrentThread = Thread({
                    try {
                        assertEquals(1_500L, store.readMaxManifestIssuedAt())
                        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, 2_000L))
                        assertEquals(2_000L, store.readMaxManifestIssuedAt())
                    } catch (t: Throwable) {
                        raceError.compareAndSet(null, t)
                    }
                }, "k5-concurrent-reading").apply { isDaemon = true }
                concurrentThread.start()
                concurrentThread.join(5_000L)
                assertFalse("thread concorrente não pode travar", concurrentThread.isAlive)
                installedVersionCallsAfterRace.set(0)
            }
            nowMs
        }

        UpdateRuntime.runStartupTasks(app)

        assertTrue("corrida deve ocorrer entre fetcher e rechecagem sob scopeLock", raceTriggered.get())
        assertNull("erro na thread concorrente: ${raceError.get()}", raceError.get())
        assertEquals(0, installedVersionCallsAfterRace.get())
        assertEquals(2_000L, store.readMaxManifestIssuedAt())
        assertNotNull("aviso válido não pode ser limpo por leitura superada sob scopeLock", trayNotice())
        assertFalse(store.isNotificationCleared())
    }

    // ---------- 2. cleanupDeadInstallSession e cleanOldUpdatesAfterPackageReplaced ----------

    @Test(timeout = 30_000)
    fun `cleanupDeadInstallSession handles installed expired withdrawn newer and fallback offers`() {
        // (1) Versão já instalada (<= installed): preserva oferta mais nova v7 no cache e limpa pending da v6.
        val (apk6Installed, v6Installed) = sampleUpdate(6)
        val (_, v7Cached) = sampleUpdate(7)
        store.writeCachedUpdate(v7Cached, manifestIssuedAt = 2_000L)
        store.writePendingPermissionReturn(versionCode = 6, requestedAtMs = nowMs, requestedAtElapsedMs = elapsedMs, bootCount = bootCount)
        UpdateRuntime.installedVersionCodeProvider = { 6 }
        UpdateRuntime.sessionInfoChecker = { _, _ -> false }
        UpdateRuntime.setAwaitingInstallForTest(v6Installed, sessionId = 101)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(101, Intent("test.confirm.101"), launchedFromReceiver = false),
        )
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(UpdateCheckState.Available(v7Cached), UpdateRuntime.state.value)
        assertEquals(v7Cached, store.readCachedUpdate())
        assertNull(store.readPendingPermissionReturn())
        assertFalse(apk6Installed.exists())

        // (2) Oferta expirada: limpa tudo e transiciona para Failed(EXPIRED).
        resetUpdateEnv()
        val (apk6Exp, v6Exp) = sampleUpdate(6, expiresAt = nowMs + 500L)
        store.writeCachedUpdate(v6Exp, manifestIssuedAt = 2_000L)
        UpdateRuntime.sessionInfoChecker = { _, _ -> false }
        UpdateRuntime.setAwaitingInstallForTest(v6Exp, sessionId = 102)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(102, Intent("test.confirm.102"), launchedFromReceiver = false),
        )
        nowMs += 1_000L
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(UpdateCheckState.Failed(UpdateErrorKind.EXPIRED), UpdateRuntime.state.value)
        assertNull(store.readCachedUpdate())
        assertFalse(apk6Exp.exists())

        // (3a) Oferta retirada sem substituta: limpa aviso na bandeja.
        resetUpdateEnv()
        val (apk6W1, v6W1) = sampleUpdate(6)
        store.writeCachedUpdate(v6W1, manifestIssuedAt = 2_000L)
        assertTrue(UpdateNotification(app).notifyIfNew(v6W1, installedVersionCode = 5, manifestIssuedAt = 2_000L))
        assertTrue(store.admitManifestIssuedAt(3_000L))
        UpdateRuntime.sessionInfoChecker = { _, _ -> false }
        UpdateRuntime.setAwaitingInstallForTest(v6W1, sessionId = 103)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(103, Intent("test.confirm.103"), launchedFromReceiver = false),
        )
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertFalse(apk6W1.exists())
        assertNull("sem substituta, aviso retirado deve sair da bandeja", trayNotice())

        // (3b) Oferta retirada COM substituta v7 válida: preserva aviso de v7 na bandeja (bf903de35).
        resetUpdateEnv()
        val (apk6W2, v6W2) = sampleUpdate(6)
        val (apk7W2, v7W2) = sampleUpdate(7)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6W2, manifestIssuedAt = 2_000L))
        UpdateRuntime.setAwaitingInstallForTest(v6W2, sessionId = 104)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(104, Intent("test.confirm.104"), launchedFromReceiver = false),
        )
        // Aviso e cache da v7 com carimbo maior que v6.
        store.writeCachedUpdate(v7W2, manifestIssuedAt = 3_000L)
        assertTrue(UpdateNotification(app).notifyIfNew(v7W2, installedVersionCode = 5, manifestIssuedAt = 3_000L))
        assertTrue(store.admitManifestIssuedAt(3_000L))
        UpdateRuntime.sessionInfoChecker = { _, _ -> false }
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(UpdateCheckState.Available(v7W2), UpdateRuntime.state.value)
        assertEquals(v7W2, UpdateRuntime.availableBannerUpdate.value)
        assertFalse(apk6W2.exists())
        assertTrue(apk7W2.exists())
        assertNotNull("com substituta v7 válida, aviso deve ser preservado", trayNotice())
        assertFalse(store.isNotificationCleared())

        // (4) Oferta mais nova em cache (sem retirada de v6): promove v7 e apaga apk de v6.
        resetUpdateEnv()
        val (apk6Old, v6Old) = sampleUpdate(6)
        val (apk7New, v7New) = sampleUpdate(7)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6Old, manifestIssuedAt = 3_000L))
        UpdateRuntime.setAwaitingInstallForTest(v6Old, sessionId = 105)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(105, Intent("test.confirm.105"), launchedFromReceiver = false),
        )
        store.writeCachedUpdate(v7New, manifestIssuedAt = 3_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        UpdateRuntime.sessionInfoChecker = { _, _ -> false }
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(UpdateCheckState.Available(v7New), UpdateRuntime.state.value)
        assertFalse(apk6Old.exists())
        assertTrue(apk7New.exists())

        // (5) Fallback: preserva oferta e APK conferido em disco.
        resetUpdateEnv()
        val (apk6Keep, v6Keep) = sampleUpdate(6)
        val abandoned = Collections.synchronizedList(mutableListOf<Int>())
        UpdateRuntime.sessionInfoChecker = { _, _ -> false }
        UpdateRuntime.sessionAbandoner = { _, id -> abandoned += id }
        UpdateRuntime.setAwaitingInstallForTest(v6Keep, sessionId = 106)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(106, Intent("test.confirm.106"), launchedFromReceiver = false),
        )
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(UpdateCheckState.Available(v6Keep), UpdateRuntime.state.value)
        assertEquals(listOf(106), abandoned)
        assertTrue(apk6Keep.exists())
    }

    @Test(timeout = 30_000)
    fun `cleanOldUpdatesAfterPackageReplaced skips cleanup while operation is active and cleans when idle`() {
        val dir = UpdateCleanup.updatesDir(app).apply { mkdirs() }
        val partFile = File(dir, "6.apk.part").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val oldApk = File(dir, "5.apk").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val (_, v6) = sampleUpdate(6)
        val inDownload = CountDownLatch(1)
        val release = CountDownLatch(1)
        UpdateRuntime.apkDownloader = { _, _, _, _ ->
            inDownload.countDown()
            release.await(5, TimeUnit.SECONDS)
            throw UpdateDownloadException(UpdateDownloadFailure.NETWORK_ERROR, "stop")
        }
        File(dir, "6.apk").delete()
        UpdateRuntime.setAvailableUpdateForTest(v6)
        try {
            UpdateRuntime.startUpdate(app, v6)
            assertTrue(inDownload.await(5, TimeUnit.SECONDS))
            assertEquals(0, UpdateRuntime.cleanOldUpdatesAfterPackageReplaced(app))
            assertTrue(".part ativo não pode ser removido", partFile.exists())
            assertTrue("APK antigo também fica até ocioso", oldApk.exists())
        } finally {
            release.countDown()
        }
        UpdateRuntime.awaitIdleForTest()

        assertEquals(2, UpdateRuntime.cleanOldUpdatesAfterPackageReplaced(app))
        assertFalse(partFile.exists())
        assertFalse(oldApk.exists())
    }

    // ---------- 3. isOutOfSpaceError ----------

    @Test
    fun `isOutOfSpaceError covers errno allocate insufficient storage suppressed and cycles`() {
        assertTrue(isOutOfSpaceError(ErrnoException("write", OsConstants.ENOSPC)))
        assertTrue(isOutOfSpaceError(RuntimeException("Failed to allocate 1048576 because only 512 allocatable")))
        assertTrue(isOutOfSpaceError(IllegalStateException("INSTALL_FAILED_INSUFFICIENT_STORAGE")))
        assertTrue(isOutOfSpaceError(IOException("write failed: ENOSPC (No space left on device)")))
        assertFalse("ENOSPC em não-IOException não deve gerar falso positivo", isOutOfSpaceError(RuntimeException("ENOSPC")))

        // Erro aninhado em suppressed.
        val root = RuntimeException("outer")
        root.addSuppressed(IllegalStateException("Failed to allocate 2048 because only 100 allocatable"))
        assertTrue(isOutOfSpaceError(root))

        // Ciclo entre cause e suppressed não entra em loop infinito.
        val a = RuntimeException("a")
        val b = IOException("b")
        a.initCause(b)
        b.initCause(a)
        a.addSuppressed(b)
        b.addSuppressed(a)
        assertFalse(isOutOfSpaceError(a))

        assertEquals(
            UpdateFailureReason.STORAGE_FULL,
            classifyInstallException(RuntimeException("INSTALL_FAILED_INSUFFICIENT_STORAGE")),
        )
        assertEquals(
            UpdateFailureReason.INSTALL_FAILED,
            classifyInstallException(RuntimeException("boom")),
        )
    }

    // ---------- 4. commit() em fundo e janela monotônica de PendingPermissionReturn ----------

    @Test
    fun `background timestamp writes use commit instead of apply`() {
        val commits = AtomicInteger(0)
        val applies = AtomicInteger(0)
        val delegate = prefs
        val spyPrefs = object : SharedPreferences by delegate {
            override fun edit(): SharedPreferences.Editor {
                val real = delegate.edit()
                return object : SharedPreferences.Editor by real {
                    override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                        real.putLong(key, value)
                        return this
                    }

                    override fun remove(key: String?): SharedPreferences.Editor {
                        real.remove(key)
                        return this
                    }

                    override fun commit(): Boolean {
                        commits.incrementAndGet()
                        return real.commit()
                    }

                    override fun apply() {
                        applies.incrementAndGet()
                        real.apply()
                    }
                }
            }
        }
        val wrapped = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == SharedPrefsUpdateCheckStore.PREFS_NAME) spyPrefs else super.getSharedPreferences(name, mode)
        }
        val spyStore = SharedPrefsUpdateCheckStore(wrapped)
        spyStore.writeLastCheckMs(1_000L)
        spyStore.writeLastFailureMs(2_000L)
        spyStore.writeLastBackgroundCheckMs(3_000L)
        spyStore.writeLastBackgroundSuccessMs(4_000L)
        assertEquals(4, commits.get())
        assertEquals(0, applies.get())
    }

    @Test
    fun `pending permission return window uses elapsedClock and bootCount with legacy fallback`() {
        val (_, v6) = sampleUpdate(6)
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        UpdateRuntime.setAvailableUpdateForTest(v6)
        UpdateRuntime.canInstallChecker = { false }
        UpdateRuntime.permissionSettingsOpener = { true }

        // Entra em NeedsPermission e grava janela monotônica com bootCount = 7, elapsed = 10_000.
        UpdateRuntime.startUpdate(app, v6)
        UpdateRuntime.openPermissionSettings(app)
        val saved = store.readPendingPermissionReturnWindow()
        assertNotNull(saved)
        assertEquals(6, saved?.pending?.versionCode)
        assertEquals(elapsedMs, saved?.requestedAtElapsedMs)
        assertEquals(bootCount, saved?.bootCount)

        // Sobrescrita legada com 2 args remove sobras de elapsed/bootCount.
        store.writePendingPermissionReturn(versionCode = 6, requestedAtMs = nowMs)
        val legacy = store.readPendingPermissionReturnWindow()
        assertNotNull(legacy)
        assertNull(legacy?.requestedAtElapsedMs)
        assertNull(legacy?.bootCount)
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_ELAPSED_MS))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_BOOT_COUNT))

        // Retorno pós-Process Death dentro de 10 min monotônicos mesmo com relógio de parede saltado +1h.
        store.writePendingPermissionReturn(
            versionCode = 6,
            requestedAtMs = nowMs,
            requestedAtElapsedMs = elapsedMs,
            bootCount = bootCount,
        )
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.canInstallChecker = { true }
        UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated -> onCreated(201); 201 }
        val wallJump = baseNowMs + 60L * 60_000L
        val elapsedWithin = elapsedMs + UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS - 1L
        UpdateRuntime.clockMillis = { wallJump }
        UpdateRuntime.elapsedClock = { elapsedWithin }
        StoppedWithoutWarning.bootCountProvider = { bootCount }
        UpdateRuntime.setAvailableUpdateForTest(v6.copy(expiresAt = wallJump + 86_400_000L))
        UpdateRuntime.onResumeInUpdatePanel(app)
        UpdateRuntime.awaitIdleForTest()
        assertEquals(UpdateCheckState.AwaitingConfirmation(v6.copy(expiresAt = wallJump + 86_400_000L)), UpdateRuntime.state.value)
        assertNull(store.readPendingPermissionReturn())

        // Mudança de BOOT_COUNT expira a marca mesmo com elapsed menor que 10 min.
        store.writePendingPermissionReturn(
            versionCode = 6,
            requestedAtMs = nowMs,
            requestedAtElapsedMs = elapsedMs,
            bootCount = bootCount,
        )
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        val canInstallCalled = AtomicBoolean(false)
        UpdateRuntime.canInstallChecker = {
            canInstallCalled.set(true)
            true
        }
        UpdateRuntime.clockMillis = { nowMs + 1_000L }
        UpdateRuntime.elapsedClock = { elapsedMs + 1_000L }
        StoppedWithoutWarning.bootCountProvider = { bootCount + 1 }
        UpdateRuntime.setAvailableUpdateForTest(v6)
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertFalse("BOOT_COUNT diferente deve invalidar janela sem consultar canInstallChecker", canInstallCalled.get())
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertNull(store.readPendingPermissionReturn())

        // Fallback de relógio de parede quando bootCount < 0.
        store.writePendingPermissionReturn(
            versionCode = 6,
            requestedAtMs = nowMs,
            requestedAtElapsedMs = elapsedMs,
            bootCount = bootCount,
        )
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.canInstallChecker = { false }
        UpdateRuntime.clockMillis = { nowMs + 5_000L }
        UpdateRuntime.elapsedClock = { elapsedMs + UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS + 10_000L }
        StoppedWithoutWarning.bootCountProvider = { -1 }
        UpdateRuntime.setAvailableUpdateForTest(v6)
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(
            UpdateCheckState.NeedsPermission(v6, permissionStillDenied = true),
            UpdateRuntime.state.value,
        )
    }

    @Test(timeout = 30_000)
    fun `onResumeInUpdatePanel after process death hydrates Idle state before consuming pending permission return`() {
        val (_, v6) = sampleUpdate(6)
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        store.writePendingPermissionReturn(
            versionCode = 6,
            requestedAtMs = nowMs,
            requestedAtElapsedMs = elapsedMs,
            bootCount = bootCount,
        )

        // Simula processo recém-recriado: estado ainda é Idle (sem setAvailableUpdateForTest).
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.canInstallChecker = { true }
        UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated -> onCreated(209); 209 }
        UpdateRuntime.clockMillis = { nowMs + 5_000L }
        UpdateRuntime.elapsedClock = { elapsedMs + 5_000L }
        StoppedWithoutWarning.bootCountProvider = { bootCount }
        assertTrue(
            UpdateRuntime.state.value is UpdateCheckState.NotConfigured ||
                UpdateRuntime.state.value is UpdateCheckState.Idle,
        )

        // Também garante que bootCountProvider roda fora de scopeLock.
        StoppedWithoutWarning.bootCountProvider = {
            assertFalse("bootCountProvider não pode rodar segurando scopeLock", UpdateRuntime.holdsScopeLockForTest())
            bootCount
        }

        UpdateRuntime.onResumeInUpdatePanel(app)
        UpdateRuntime.awaitIdleForTest()

        assertEquals(UpdateCheckState.AwaitingConfirmation(v6), UpdateRuntime.state.value)
        assertNull("marca consumida após hidratar e retomar", store.readPendingPermissionReturn())
    }

    @Test
    fun `onResumeInUpdatePanel preserves pending permission return when Idle and config is not ready yet`() {
        val (_, v6) = sampleUpdate(6)
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        store.writePendingPermissionReturn(
            versionCode = 6,
            requestedAtMs = nowMs,
            requestedAtElapsedMs = elapsedMs,
            bootCount = bootCount,
        )

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { null }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.clockMillis = { nowMs + 5_000L }
        UpdateRuntime.elapsedClock = { elapsedMs + 5_000L }
        StoppedWithoutWarning.bootCountProvider = { bootCount }
        assertEquals(UpdateCheckState.NotConfigured, UpdateRuntime.state.value)

        UpdateRuntime.onResumeInUpdatePanel(app)
        assertNotNull(
            "enquanto em NotConfigured/Idle com cache válido e dentro da janela, a marca não pode ser apagada",
            store.readPendingPermissionReturn(),
        )
    }

    // ---------- 5. isWithinJumpDrift overflow / Long.MIN_VALUE ----------

    private class TrackingClockStore(
        @Volatile var value: Instant? = null,
        @Volatile var pendingJump: PendingClockJump? = null,
    ) : ActivationClockStore {
        @Volatile var pendingJumpWrites = 0

        @Synchronized override fun read(): Instant? = value
        @Synchronized override fun write(value: Instant) { this.value = value }
        @Synchronized override fun readPendingJump(): PendingClockJump? = pendingJump
        @Synchronized override fun writePendingJump(jump: PendingClockJump?) {
            pendingJumpWrites++
            pendingJump = jump
        }
    }

    @Test(timeout = 30_000)
    fun `isWithinJumpDrift rejects Long MIN_VALUE overflow in both subtract stages and underflow wrap`() = runBlocking {
        val keys = TestKeys(temporary.newFolder("vault-0453"))
        val device = DeviceCode.deviceIdFor("0123456789abcdef", "com.barberflow.app")
        val t0 = Instant.parse("2026-12-20T12:00:00Z")
        val expires = t0.plus(Duration.ofDays(180))
        val fiveHours = Duration.ofHours(5).toMillis()

        // (1) Salto persistido válido (wallMs = Long.MAX_VALUE > 0L) com 5h acumuladas:
        // wallDelta - upDelta resulta exatamente em Long.MIN_VALUE (testa a guarda drift != Long.MIN_VALUE).
        // Sem o fix, abs(Long.MIN_VALUE) > JUMP_DRIFT_MS é falso e as 5h+upDelta confirmam o salto.
        var wall = t0
        var up = 1_000L
        val store1 = MemoryActivationStore()
        val clockStore1 = TrackingClockStore()
        val first = ActivationController(store1, keys.verifier, { device }, clockStore1, uptime = { up }, bootCount = { 1 }, clock = { wall })
        first.initialize()
        assertEquals(ActivationResult.ACTIVATED, first.activate(keys.paidToken(device, t0, expires)))
        val wallMs1 = t0.plus(Duration.ofDays(2)).toEpochMilli()
        val upDelta = wallMs1 + 1L
        clockStore1.pendingJump = PendingClockJump(Long.MAX_VALUE, 1_000L, fiveHours, 1)
        wall = Instant.ofEpochMilli(wallMs1)
        up = 1_000L + upDelta
        val restarted1 = ActivationController(store1, keys.verifier, { device }, clockStore1, uptime = { up }, bootCount = { 1 }, clock = { wall })
        restarted1.initialize()
        assertTrue(restarted1.view().clockJumpPending)
        restarted1.checkpointClock()
        assertEquals(PendingClockJump(wallMs1, 1_000L + upDelta, 0L, 1), clockStore1.pendingJump)
        assertEquals(t0, clockStore1.value)

        // (2) Segunda subtração produz Long.MIN_VALUE: não pode confirmar o salto.
        wall = t0
        up = 0L
        val store2 = MemoryActivationStore()
        val clockStore2 = TrackingClockStore()
        val c2 = ActivationController(store2, keys.verifier, { device }, clockStore2, uptime = { up }, bootCount = { 1 }, clock = { wall })
        c2.initialize()
        assertEquals(ActivationResult.ACTIVATED, c2.activate(keys.paidToken(device, t0, expires)))
        wall = Instant.ofEpochMilli(Long.MAX_VALUE)
        assertTrue(c2.view().clockJumpPending)
        val wallMs2 = t0.plus(Duration.ofDays(2)).toEpochMilli()
        wall = Instant.ofEpochMilli(wallMs2)
        up = wallMs2 + 1L
        assertTrue(c2.view().clockJumpPending)
        c2.checkpointClock()
        assertEquals(PendingClockJump(wallMs2, wallMs2 + 1L, 0L, 1), clockStore2.pendingJump)
        assertEquals(t0, clockStore2.value)

        // (3) Underflow embrulhando em persistClockIfChanged não pode avançar o salto pendente.
        val store3 = MemoryActivationStore()
        val clockStore3 = TrackingClockStore()
        val initialJump = PendingClockJump(Long.MAX_VALUE, 0L, Duration.ofHours(3).toMillis(), 1)
        val init3 = ActivationController(store3, keys.verifier, { device }, clockStore3, uptime = { 0L }, bootCount = { 1 }, clock = { t0 })
        init3.initialize()
        assertEquals(ActivationResult.ACTIVATED, init3.activate(keys.paidToken(device, t0, expires)))
        clockStore3.pendingJump = initialJump
        val midTickShift = AtomicBoolean(false)
        val clockCalls = AtomicInteger(0)
        val uptimeCalls = AtomicInteger(0)
        val restarted3 = ActivationController(
            store3,
            keys.verifier,
            { device },
            clockStore3,
            uptime = { if (midTickShift.get() && uptimeCalls.incrementAndGet() >= 2) 10_000L else 0L },
            bootCount = { 1 },
            clock = {
                if (midTickShift.get() && clockCalls.incrementAndGet() >= 2) {
                    Instant.ofEpochMilli(Long.MIN_VALUE)
                } else {
                    Instant.ofEpochMilli(Long.MAX_VALUE)
                }
            },
        )
        restarted3.initialize()
        clockStore3.pendingJumpWrites = 0
        clockCalls.set(0)
        uptimeCalls.set(0)
        midTickShift.set(true)
        restarted3.checkpointClock()
        assertEquals(0, clockStore3.pendingJumpWrites)
        assertEquals(initialJump, clockStore3.pendingJump)
    }
}

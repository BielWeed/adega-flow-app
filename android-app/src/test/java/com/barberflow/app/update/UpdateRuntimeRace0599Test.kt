package com.barberflow.app.update

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
class UpdateRuntimeRace0599Test {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private val store: SharedPrefsUpdateCheckStore
        get() = SharedPrefsUpdateCheckStore(app)

    private val nowMs = 1_800_000_000_000L
    private lateinit var testConfig: UpdateConfiguration

    @Before
    fun setUp() {
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        testConfig = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded),
        )
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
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
        val shadowApp = shadowOf(app)
        while (shadowApp.nextStartedActivity != null) {
            // limpa intents pendentes
        }
    }

    private fun writeApk(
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

    @Test(timeout = 30_000)
    fun `onResumeInUpdatePanel clears pending confirm intent even when activeSessionId is minus one`() {
        val (_, v6) = writeApk(6)
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 500)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(
                sessionId = 500,
                confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL.500"),
                launchedFromReceiver = false,
            ),
        )

        // Simula perda de activeSessionId mantendo AwaitingConfirmation e o confirmIntent pendente.
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = -1)
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertNull("sem activeSessionId não deve abrir confirmação", shadowOf(app).nextStartedActivity)

        // Mesmo que outra sessão fique ativa depois, o confirmIntent antigo já foi limpo.
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 501)
        UpdateRuntime.onResumeInUpdatePanel(app)
        assertNull("confirmIntent limpo quando activeSessionId == -1 não pode reaparecer", shadowOf(app).nextStartedActivity)
    }

    @Test(timeout = 30_000)
    fun `onResumeInUpdatePanel cleans up dead session abandons outside lock preserves apk and ignores late events`() {
        val (apk6, v6) = writeApk(6)
        val activeSessionIdField = UpdateRuntime::class.java
            .getDeclaredField("activeSessionId")
            .apply { isAccessible = true }
        val checkerCalls = AtomicInteger(0)
        val abandoned = Collections.synchronizedList(mutableListOf<Int>())
        UpdateRuntime.sessionInfoChecker = { _, id ->
            checkerCalls.incrementAndGet()
            assertFalse("sessionInfoChecker não pode rodar com scopeLock", UpdateRuntime.holdsScopeLockForTest())
            id != 610
        }
        UpdateRuntime.sessionAbandoner = { _, id ->
            assertFalse("sessionAbandoner não pode rodar com scopeLock", UpdateRuntime.holdsScopeLockForTest())
            abandoned += id
        }
        store.writeActiveInstallSession(sessionId = 610, update = v6)
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 610)
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.PendingUserAction(
                sessionId = 610,
                confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL.610"),
                launchedFromReceiver = false,
            ),
        )

        UpdateRuntime.onResumeInUpdatePanel(app)
        assertEquals(1, checkerCalls.get())
        assertEquals(listOf(610), abandoned)
        assertNull("sessão morta não deve reabrir diálogo", shadowOf(app).nextStartedActivity)
        assertEquals(-1, activeSessionIdField.getInt(UpdateRuntime))
        assertNull(UpdateRuntime.activeInstallUpdateForTest())
        assertNull(store.readActiveInstallSession())
        assertTrue("APK conferido deve ser preservado", apk6.exists())
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertEquals(v6, UpdateRuntime.availableBannerUpdate.value)

        // Broadcast tardio da sessão 610 é ignorado porque activeSessionId foi limpo.
        UpdateInstaller.dispatchInstallEvent(
            InstallCallbackEvent.Failed(610, UpdateFailureReason.INSTALL_CANCELLED),
        )
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
    }

    @Test(timeout = 30_000)
    fun `hydrateCachedUpdate clears withdrawn or expired on-screen offer when cache is null or matches screen`() {
        // 1) Cache nulo + oferta retirada pela marca d'água na tela -> UpToDate, APK apagado.
        val (apk6, v6) = writeApk(6)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, manifestIssuedAt = 2_000L))
        assertTrue(store.admitManifestIssuedAt(3_000L))
        store.writeCachedUpdate(null)
        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertFalse(apk6.exists())

        // 2) Cache igual ao da tela + retirado pela marca d'água -> UpToDate, cache e APK apagados.
        val (apk7, v7) = writeApk(7)
        store.writeCachedUpdate(v7, manifestIssuedAt = 2_000L)
        UpdateRuntime.setAvailableUpdateForTest(v7)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertNull(store.readCachedUpdate())
        assertFalse(apk7.exists())

        // 3) Controle: InstallFailed em refetchReasons permanece na tela após marca d'água.
        val (_, v8) = writeApk(8)
        store.writeCachedUpdate(v8, manifestIssuedAt = 2_000L)
        UpdateRuntime.setInstallFailedForTest(UpdateFailureReason.INVALID_PACKAGE, v8)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(
            UpdateCheckState.InstallFailed(UpdateFailureReason.INVALID_PACKAGE, v8),
            UpdateRuntime.state.value,
        )

        // 4) Cache nulo + oferta expirada na tela -> Failed(EXPIRED) e sessão desanexada.
        var currentNow = nowMs
        UpdateRuntime.clockMillis = { currentNow }
        val (_, v9) = writeApk(9, expiresAt = nowMs + 1_000L)
        val abandoned = Collections.synchronizedList(mutableListOf<Int>())
        UpdateRuntime.sessionAbandoner = { _, id -> abandoned += id }
        UpdateRuntime.setAwaitingInstallForTest(v9, sessionId = 901)
        store.writeCachedUpdate(null)
        currentNow = nowMs + 2_000L
        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Failed(UpdateErrorKind.EXPIRED), UpdateRuntime.state.value)
        assertEquals(listOf(901), abandoned)
    }

    @Test(timeout = 30_000)
    fun `failOperationFromWorker preserves APK outside refetchReasons and expires when past deadline`() {
        // 1) Erro fora de refetchReasons (DOWNLOAD_NETWORK): mantém APK e cache.
        val (apk6, v6) = writeApk(6)
        apk6.delete()
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        UpdateRuntime.setAvailableUpdateForTest(v6)
        UpdateRuntime.apkDownloader = { _, _, _, _ ->
            throw UpdateDownloadException(UpdateDownloadFailure.NETWORK_ERROR, "offline")
        }
        UpdateRuntime.startUpdate(app, v6)
        UpdateRuntime.awaitIdleForTest()
        assertEquals(
            UpdateCheckState.InstallFailed(UpdateFailureReason.DOWNLOAD_NETWORK, v6),
            UpdateRuntime.state.value,
        )
        assertEquals(v6, store.readCachedUpdate())
        assertNull(UpdateRuntime.activeInstallUpdateForTest())

        // 2) Expiração durante apkValidator antes de falhar -> Failed(EXPIRED) e APK apagado.
        var currentNow = nowMs
        UpdateRuntime.clockMillis = { currentNow }
        val (apk7, v7) = writeApk(7, expiresAt = nowMs + 1_000L)
        store.writeCachedUpdate(v7, manifestIssuedAt = 2_000L)
        UpdateRuntime.setAvailableUpdateForTest(v7)
        UpdateRuntime.apkValidator = { _, _, _ ->
            currentNow = nowMs + 5_000L
            ApkValidationResult.Invalid(ApkValidationError.PACKAGE_MISMATCH)
        }
        UpdateRuntime.startUpdate(app, v7)
        UpdateRuntime.awaitIdleForTest()
        assertEquals(UpdateCheckState.Failed(UpdateErrorKind.EXPIRED), UpdateRuntime.state.value)
        assertNull(store.readCachedUpdate())
        assertFalse(apk7.exists())
    }

    @Test(timeout = 30_000)
    fun `canInstallChecker race revalidates withdrawal and expiration instead of entering NeedsPermission`() {
        // 1) Oferta substituída por v8 enquanto canInstallChecker roda fora da trava (2a chamada).
        val (apk7, v7) = writeApk(7)
        val (apk8, v8) = writeApk(8)
        val enteredCheck = CountDownLatch(1)
        val releaseCheck = CountDownLatch(1)
        val checkCalls1 = AtomicInteger(0)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 2_000L))
        UpdateRuntime.canInstallChecker = {
            if (checkCalls1.incrementAndGet() == 1) {
                true
            } else {
                enteredCheck.countDown()
                assertTrue(releaseCheck.await(5, TimeUnit.SECONDS))
                false
            }
        }
        UpdateRuntime.startUpdate(app, v7)
        assertTrue(enteredCheck.await(5, TimeUnit.SECONDS))
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v8, manifestIssuedAt = 3_000L))
        releaseCheck.countDown()
        UpdateRuntime.awaitIdleForTest()
        assertEquals(UpdateCheckState.Available(v8), UpdateRuntime.state.value)
        assertEquals(v8, UpdateRuntime.availableBannerUpdate.value)
        assertFalse("7.apk deve ser apagado", apk7.exists())
        assertTrue("8.apk deve ser mantido", apk8.exists())

        // 2) Oferta expirada enquanto canInstallChecker roda fora da trava (2a chamada).
        var currentNow = nowMs
        UpdateRuntime.clockMillis = { currentNow }
        val (apk9, v9) = writeApk(9, expiresAt = nowMs + 1_000L)
        val checkCalls2 = AtomicInteger(0)
        store.writeCachedUpdate(v9, manifestIssuedAt = 4_000L)
        UpdateRuntime.setAvailableUpdateForTest(v9)
        UpdateRuntime.canInstallChecker = {
            if (checkCalls2.incrementAndGet() == 1) {
                true
            } else {
                currentNow = nowMs + 2_000L
                false
            }
        }
        UpdateRuntime.startUpdate(app, v9)
        UpdateRuntime.awaitIdleForTest()
        assertEquals(UpdateCheckState.Failed(UpdateErrorKind.EXPIRED), UpdateRuntime.state.value)
        assertNull(store.readCachedUpdate())
        assertFalse(apk9.exists())
    }

    @Test(timeout = 30_000)
    fun `preInstall revalidates withdrawal and skips apkInstaller`() {
        val (apk7, v7) = writeApk(7)
        val installCalls = AtomicInteger(0)
        val inCheck = CountDownLatch(1)
        val releaseCheck = CountDownLatch(1)
        val checkCalls = AtomicInteger(0)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 2_000L))
        UpdateRuntime.canInstallChecker = {
            if (checkCalls.incrementAndGet() == 1) {
                true
            } else {
                inCheck.countDown()
                assertTrue(releaseCheck.await(5, TimeUnit.SECONDS))
                true
            }
        }
        UpdateRuntime.apkInstaller = { _, _, _, _, _ ->
            installCalls.incrementAndGet()
            700
        }

        UpdateRuntime.startUpdate(app, v7)
        assertTrue(inCheck.await(5, TimeUnit.SECONDS))
        assertTrue(UpdateRuntime.publishBackgroundNoUpdate(app, readingIssuedAt = 3_000L))
        releaseCheck.countDown()
        UpdateRuntime.awaitIdleForTest()

        assertEquals("apkInstaller não pode rodar para versão retirada", 0, installCalls.get())
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertFalse(apk7.exists())
    }

    @Test(timeout = 30_000)
    fun `hydrateActiveInstallSession abandons live withdrawn persisted session outside scopeLock`() {
        val (_, v6) = writeApk(6)
        val sessionId = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        assertNotNull(app.packageManager.packageInstaller.getSessionInfo(sessionId))
        val abandoned = Collections.synchronizedList(mutableListOf<Int>())
        val heldScopeLock = AtomicBoolean(false)

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        assertTrue(store.writeActiveInstallSession(sessionId, v6))

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id ->
            heldScopeLock.set(UpdateRuntime.holdsScopeLockForTest())
            abandoned += id
        }

        UpdateRuntime.ensureStartupCleanup(app)

        assertNull(store.readActiveInstallSession())
        assertEquals(listOf(sessionId), abandoned)
        assertFalse("sessionAbandoner não pode rodar segurando scopeLock", heldScopeLock.get())
    }

    @Test(timeout = 30_000)
    fun `acceptReadingOfferLocked deletes apk of detached active session when higher offer arrives`() {
        val (apk6, v6) = writeApk(6)
        val (apk7, v7) = writeApk(7)
        val sessionId = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL),
        )
        val abandoned = Collections.synchronizedList(mutableListOf<Int>())

        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.writeActiveInstallSession(sessionId, v6))

        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.sessionAbandoner = { _, id -> abandoned += id }

        UpdateRuntime.ensureStartupCleanup(app)
        assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
        assertEquals(v6, UpdateRuntime.activeInstallUpdateForTest())
        assertTrue("pré-condição: 6.apk existe antes da substituição", apk6.exists())

        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 3_000L))
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        assertNull(UpdateRuntime.activeInstallUpdateForTest())
        assertEquals(listOf(sessionId), abandoned)
        assertFalse("6.apk da sessão retirada deve ser apagado", apk6.exists())
        assertTrue("7.apk da nova oferta deve ser mantido", apk7.exists())
    }
}

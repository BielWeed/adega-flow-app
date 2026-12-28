package com.barberflow.app.update

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 0.4.50 (porta do Salão em Dia 0.5.10.1): `hydrateCachedUpdate` com o cache RETIRADO pela marca d'água (stamp < watermark) de uma
 * versão (7) diferente da que a tela mostra (6) também expira ou retira a oferta da tela, como o ramo `cached == null` já fazia.
 * Antes só a oferta da MESMA versão do cache saía: AwaitingConfirmation/NeedsPermission/InstallFailed da 6 ficavam vivos em processo
 * quente, com a 6 já fora do canal.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateRuntime0450Test {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private val store: SharedPrefsUpdateCheckStore
        get() = SharedPrefsUpdateCheckStore(app)

    private val nowMs = 1_800_000_000_000L
    private val abandoned = Collections.synchronizedList(mutableListOf<Int>())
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
        abandoned.clear()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { nowMs }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateRuntime.canInstallChecker = { true }
        UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
        UpdateRuntime.sessionAbandoner = { _, id ->
            abandoned += id
            assertFalse("o abandono da sessão roda FORA do scopeLock", UpdateRuntime.holdsScopeLockForTest())
        }
    }

    @After
    fun tearDown() {
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun writeApk(versionCode: Int, expiresAt: Long = nowMs + 86_400_000L): Pair<File, VerifiedUpdate> {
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

    /**
     * Processo quente com a v6 em tela (carimbo 1_000 na memória) e a v7 (carimbo 2_000) no cache; depois o canal passa a 3_000 e a
     * v7 fica retirada. Devolve o APK e a oferta de cada versão.
     */
    private fun hotProcessWithWithdrawnCachedV7(
        v7ExpiresAt: Long = nowMs + 86_400_000L,
        enterState: (VerifiedUpdate) -> Unit,
    ): Triple<File, File, VerifiedUpdate> {
        val (apk6, v6) = writeApk(6)
        val (apk7, baseV7) = writeApk(7)
        val v7 = baseV7.copy(expiresAt = v7ExpiresAt)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, manifestIssuedAt = 1_000L))
        enterState(v6)
        store.writeCachedUpdate(v7, manifestIssuedAt = 2_000L)
        store.writeLastNotifiedVersionCode(7, manifestIssuedAt = 2_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        return Triple(apk6, apk7, v6)
    }

    private fun assertWithdrawnV7Gone(apk7: File) {
        assertNull("o cache retirado da v7 sai", store.readCachedUpdate())
        assertFalse("7.apk retirado é apagado", apk7.exists())
    }

    @Test(timeout = 30_000)
    fun `withdrawn cached v7 also withdraws the v6 offer in AwaitingConfirmation and abandons its session`() {
        val (apk6, apk7, _) = hotProcessWithWithdrawnCachedV7 { v6 ->
            UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 86)
        }

        UpdateRuntime.ensureStartupCleanup(app)

        assertWithdrawnV7Gone(apk7)
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertFalse("6.apk retirado é apagado", apk6.exists())
        assertEquals(listOf(86), abandoned)
        assertNull(UpdateRuntime.activeInstallUpdateForTest())
    }

    @Test(timeout = 30_000)
    fun `withdrawn cached v7 also withdraws the v6 offer in NeedsPermission`() {
        val (apk6, apk7, _) = hotProcessWithWithdrawnCachedV7 { v6 ->
            UpdateRuntime.canInstallChecker = { false }
            UpdateRuntime.startUpdate(app, v6)
            assertEquals(UpdateCheckState.NeedsPermission(v6), UpdateRuntime.state.value)
        }

        UpdateRuntime.ensureStartupCleanup(app)

        assertWithdrawnV7Gone(apk7)
        assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertFalse("6.apk retirado é apagado", apk6.exists())
    }

    @Test(timeout = 30_000)
    fun `withdrawn cached v7 also withdraws the v6 offer in Available and in a retryable InstallFailed`() {
        val scenarios = listOf(
            "Available" to { v6: VerifiedUpdate -> UpdateRuntime.setAvailableUpdateForTest(v6) },
            "InstallFailedRetryable" to { v6: VerifiedUpdate ->
                UpdateRuntime.setInstallFailedForTest(UpdateFailureReason.DOWNLOAD_NETWORK, v6)
            },
        )
        for ((label, enter) in scenarios) {
            setUp()
            val (apk6, apk7, _) = hotProcessWithWithdrawnCachedV7(enterState = enter)

            UpdateRuntime.ensureStartupCleanup(app)

            assertWithdrawnV7Gone(apk7)
            assertEquals("$label deve ir para UpToDate", UpdateCheckState.UpToDate, UpdateRuntime.state.value)
            assertNull("$label deve limpar o banner", UpdateRuntime.availableBannerUpdate.value)
            assertFalse("$label deve apagar 6.apk", apk6.exists())
            assertTrue("$label não tinha sessão para abandonar", abandoned.isEmpty())
        }
    }

    @Test(timeout = 30_000)
    fun `withdrawn cached v7 keeps a v6 InstallFailed that is in refetchReasons on screen`() {
        val (_, apk7, v6) = hotProcessWithWithdrawnCachedV7 { v6 ->
            UpdateRuntime.setInstallFailedForTest(UpdateFailureReason.INVALID_PACKAGE, v6)
        }

        UpdateRuntime.ensureStartupCleanup(app)

        assertWithdrawnV7Gone(apk7)
        assertEquals(
            "a falha de refetchReasons segue na tela (o botão dela já consulta o canal)",
            UpdateCheckState.InstallFailed(UpdateFailureReason.INVALID_PACKAGE, v6),
            UpdateRuntime.state.value,
        )
        assertTrue(abandoned.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `withdrawn cached v7 expires a v6 offer in AwaitingConfirmation that is already past its deadline`() {
        val (apk6, apk7, v6) = hotProcessWithWithdrawnCachedV7(v7ExpiresAt = nowMs + 86_400_000L + 1_000L) { v6 ->
            UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 87)
            UpdateRuntime.clockMillis = { v6.expiresAt }
        }
        assertTrue(isUpdateExpired(v6, UpdateRuntime.clockMillis()))

        UpdateRuntime.ensureStartupCleanup(app)

        assertWithdrawnV7Gone(apk7)
        assertEquals(UpdateCheckState.Failed(UpdateErrorKind.EXPIRED), UpdateRuntime.state.value)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertFalse("6.apk vencido é apagado", apk6.exists())
        assertEquals(listOf(87), abandoned)
    }

    @Test(timeout = 30_000)
    fun `withdrawn cached v7 leaves the v6 on screen when its stamp is unknown`() {
        val (apk6, v6) = writeApk(6)
        val (apk7, v7) = writeApk(7)
        // v6 chega à tela sem carimbo (0L, nunca passou por uma leitura do canal neste processo).
        UpdateRuntime.setAvailableUpdateForTest(v6)
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 88)
        store.writeCachedUpdate(v7, manifestIssuedAt = 2_000L)
        store.writeLastNotifiedVersionCode(7, manifestIssuedAt = 2_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))

        UpdateRuntime.ensureStartupCleanup(app)

        assertWithdrawnV7Gone(apk7)
        assertEquals(
            "sem carimbo conhecido não há prova de retirada da v6",
            UpdateCheckState.AwaitingConfirmation(v6),
            UpdateRuntime.state.value,
        )
        assertTrue("a sessão da v6 não pode ser abandonada", abandoned.isEmpty())
        assertTrue("6.apk fica no disco", apk6.exists())
    }

    @Test(timeout = 30_000)
    fun `valid cached v7 does not touch the v6 session in AwaitingConfirmation`() {
        val (apk6, v6) = writeApk(6)
        val (apk7, v7) = writeApk(7)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, manifestIssuedAt = 1_000L))
        UpdateRuntime.setAwaitingInstallForTest(v6, sessionId = 89)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 3_000L))

        UpdateRuntime.ensureStartupCleanup(app)

        assertEquals("o cache da v7 é válido (carimbo == marca d'água)", v7, store.readCachedUpdate())
        assertTrue("7.apk válido fica no disco", apk7.exists())
        assertEquals(UpdateCheckState.AwaitingConfirmation(v6), UpdateRuntime.state.value)
        assertTrue("a sessão da v6 não cai com um cache válido (K4e/K4m)", abandoned.isEmpty())
        assertTrue("6.apk da sessão ativa fica no disco", apk6.exists())
    }
}

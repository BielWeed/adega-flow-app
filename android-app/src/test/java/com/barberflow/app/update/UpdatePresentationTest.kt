package com.barberflow.app.update

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePresentationTest {
    private val sampleUpdate = VerifiedUpdate(
        versionCode = 6,
        versionName = "0.5.0",
        downloadUrl = "https://updates.example.test/barberflow-0.5.0.apk",
        sha256 = "a".repeat(64),
        expiresAt = 2_000L,
    )

    @Test
    fun `not configured shows friendly gray message and hides check button`() {
        val view = presentUpdateState(UpdateCheckState.NotConfigured, installedVersionName = "0.4.0")
        assertEquals("0.4.0", view.versionLabel)
        assertEquals(
            "As atualizações automáticas ainda não foram ligadas neste aparelho. Quando houver versão nova, o suporte te envia.",
            view.statusMessage,
        )
        assertEquals(UpdateStatusTone.GRAY, view.statusTone)
        assertFalse(view.isChecking)
        assertNull(view.installAction)
        assertFalse(view.showCheckButton)
        assertFalse(view.checkButtonEnabled)
        assertFalse(view.showPrivacyNote)
        assertNull(view.inlineError)
    }

    @Test
    fun `idle state allows manual check without claiming up to date`() {
        val view = presentUpdateState(UpdateCheckState.Idle, installedVersionName = "0.4.0")
        assertEquals("0.4.0", view.versionLabel)
        assertEquals(UpdateStatusTone.GRAY, view.statusTone)
        assertFalse(view.isChecking)
        assertNull(view.installAction)
        assertTrue(view.showCheckButton)
        assertEquals("Procurar atualização", view.checkButtonLabel)
        assertTrue(view.checkButtonEnabled)
        assertTrue(view.showPrivacyNote)
    }

    @Test
    fun `checking shows searching text progress and disables repeat click`() {
        val view = presentUpdateState(UpdateCheckState.Checking, installedVersionName = "0.4.0")
        assertEquals("Procurando versão nova…", view.statusMessage)
        assertEquals(UpdateStatusTone.GRAY, view.statusTone)
        assertTrue(view.isChecking)
        assertNull(view.installAction)
        assertTrue(view.showCheckButton)
        assertEquals("Procurar atualização", view.checkButtonLabel)
        assertFalse(view.checkButtonEnabled)
    }

    @Test
    fun `up to date shows green confirmation and keeps check button`() {
        val view = presentUpdateState(UpdateCheckState.UpToDate, installedVersionName = "0.4.0")
        assertEquals("Você está na versão mais nova.", view.statusMessage)
        assertEquals(UpdateStatusTone.GREEN, view.statusTone)
        assertFalse(view.isChecking)
        assertNull(view.installAction)
        assertTrue(view.showCheckButton)
        assertEquals("Procurar atualização", view.checkButtonLabel)
        assertTrue(view.checkButtonEnabled)
    }

    @Test
    fun `available update shows orange status simple install hint and primary install button`() {
        val view = presentUpdateState(UpdateCheckState.Available(sampleUpdate), installedVersionName = "0.4.0")
        assertEquals("Versão nova disponível: 0.5.0", view.statusMessage)
        assertEquals(UpdateStatusTone.ORANGE, view.statusTone)
        assertFalse(view.isChecking)
        assertNull(view.inlineError)

        val action = view.installAction
        assertNotNull(action)
        assertEquals("Atualizar para 0.5.0", action!!.title)
        assertEquals("Baixar e instalar", action.buttonLabel)
        assertTrue("a explicação deve mencionar o passo de permitir no Android", action.hint.contains("Permitir"))
        assertFalse("a explicação deve ser uma frase simples sem quebra de linha", action.hint.contains("\n"))

        assertTrue(view.showCheckButton)
        assertEquals("Procurar atualização", view.checkButtonLabel)
        assertTrue(view.checkButtonEnabled)
    }

    @Test
    fun `available update with missing browser keeps install card and surfaces friendly error`() {
        val view = presentUpdateState(
            UpdateCheckState.Available(sampleUpdate, browserMissing = true),
            installedVersionName = "0.4.0",
        )
        assertEquals("Versão nova disponível: 0.5.0", view.statusMessage)
        assertNotNull(view.installAction)
        assertEquals(UPDATE_NO_BROWSER_MESSAGE, view.inlineError)
    }

    @Test
    fun `network failure shows friendly retry message and Tentar de novo button`() {
        val view = presentUpdateState(UpdateCheckState.Failed(UpdateErrorKind.NETWORK), installedVersionName = "0.4.0")
        assertEquals("Não deu para procurar agora. Confira a internet e tente de novo.", view.statusMessage)
        assertEquals(UpdateStatusTone.RED, view.statusTone)
        assertFalse(view.isChecking)
        assertNull(view.installAction)
        assertTrue(view.showCheckButton)
        assertEquals("Tentar de novo", view.checkButtonLabel)
        assertTrue(view.checkButtonEnabled)
    }

    @Test
    fun `security rejection shows exact refusal message without technical jargon`() {
        val view = presentUpdateState(
            UpdateCheckState.Failed(UpdateErrorKind.SECURITY_REJECTED),
            installedVersionName = "0.4.0",
        )
        assertEquals(
            "Esta atualização não passou na conferência de segurança e foi recusada.",
            view.statusMessage,
        )
        assertEquals(UpdateStatusTone.RED, view.statusTone)
        assertNull(view.installAction)
        assertTrue(view.showCheckButton)
        assertEquals("Tentar de novo", view.checkButtonLabel)
    }

    @Test
    fun `expired check asks user to retry`() {
        val view = presentUpdateState(UpdateCheckState.Failed(UpdateErrorKind.EXPIRED), installedVersionName = "0.4.0")
        assertEquals(UPDATE_EXPIRED_MESSAGE, view.statusMessage)
        assertEquals(UpdateStatusTone.RED, view.statusTone)
        assertNull(view.installAction)
        assertTrue(view.showCheckButton)
        assertEquals("Tentar de novo", view.checkButtonLabel)
    }

    @Test
    fun `classifyUpdateError distinguishes verifier security rejections from network errors`() {
        assertEquals(
            UpdateErrorKind.SECURITY_REJECTED,
            classifyUpdateError(IllegalArgumentException("Update manifest rejected")),
        )
        assertEquals(
            UpdateErrorKind.NETWORK,
            classifyUpdateError(IllegalArgumentException("Update endpoint unavailable")),
        )
        assertEquals(
            UpdateErrorKind.NETWORK,
            classifyUpdateError(IllegalArgumentException("Update deadline exceeded")),
        )
        assertEquals(
            UpdateErrorKind.NETWORK,
            classifyUpdateError(IllegalArgumentException("Manifest too large")),
        )
        assertEquals(
            UpdateErrorKind.NETWORK,
            classifyUpdateError(IOException("timeout")),
        )
        assertEquals(
            UpdateErrorKind.NETWORK,
            classifyUpdateError(RuntimeException("unexpected")),
        )
    }

    @Test
    fun `formatInstalledVersion trims blanks and falls back safely`() {
        assertEquals("0.4.0", formatInstalledVersion("0.4.0"))
        assertEquals("0.4.0", formatInstalledVersion("  0.4.0  "))
        assertEquals("—", formatInstalledVersion(""))
        assertEquals("—", formatInstalledVersion("   "))
    }

    @Test
    fun `isUpdateExpired treats exact expiration timestamp and later as expired`() {
        assertFalse(isUpdateExpired(sampleUpdate, nowEpochMs = 1_999L))
        assertTrue(isUpdateExpired(sampleUpdate, nowEpochMs = 2_000L))
        assertTrue(isUpdateExpired(sampleUpdate, nowEpochMs = 2_001L))
    }

    @Test
    fun `no state exposes technical jargon to the user`() {
        val forbidden = listOf("url", "chave", "assinatura", "sha", "manifesto", "apk", "bytes", "http")
        val states = listOf(
            UpdateCheckState.NotConfigured,
            UpdateCheckState.Idle,
            UpdateCheckState.Checking,
            UpdateCheckState.UpToDate,
            UpdateCheckState.Available(sampleUpdate, browserMissing = false),
            UpdateCheckState.Available(sampleUpdate, browserMissing = true),
            UpdateCheckState.Failed(UpdateErrorKind.NETWORK),
            UpdateCheckState.Failed(UpdateErrorKind.SECURITY_REJECTED),
            UpdateCheckState.Failed(UpdateErrorKind.EXPIRED),
        )
        for (state in states) {
            val view = presentUpdateState(state, installedVersionName = "0.4.0")
            val texts = listOfNotNull(
                view.versionLabel,
                view.statusMessage,
                view.checkButtonLabel,
                view.installAction?.title,
                view.installAction?.hint,
                view.installAction?.buttonLabel,
                view.inlineError,
                if (view.showPrivacyNote) UPDATE_PRIVACY_NOTE else null,
            )
            for (text in texts) {
                val lowered = text.lowercase()
                for (term in forbidden) {
                    assertFalse("termo técnico '$term' apareceu em '$text' ($state)", lowered.contains(term))
                }
            }
        }
    }
}

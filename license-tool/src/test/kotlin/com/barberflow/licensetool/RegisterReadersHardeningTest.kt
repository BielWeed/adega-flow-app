package com.barberflow.licensetool

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RegisterReadersHardeningTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val device = UUID.fromString("10000000-0000-4000-8000-000000000001")

    private fun fakeToken(payloadJson: String): String {
        val header = TrialRegisterReader.TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("\"typ\":\"JWT\",\"kid\":\"k\"}".toByteArray(Charsets.US_ASCII))
        val payload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payloadJson.toByteArray(Charsets.UTF_8))
        return "$header.$payload.sig"
    }

    @Test
    fun readers_parseUtf16WithZeroBytesWithoutBoxingIssues() {
        val issuedAt = Instant.parse("2026-12-01T12:00:00Z")
        val expiresAt = Instant.parse("2026-12-31T12:00:00Z")
        val trialTok = fakeToken("""{"plan":"trial","deviceId":"$device","issuedAt":"$issuedAt"}""")
        val paidTok = fakeToken("""{"plan":"monthly","deviceId":"$device","expiresAt":"$expiresAt"}""")
        val csv = "data,cliente,codigo,lic,token\r\n" +
            "2026-12-01,A,COD,1,$trialTok\r\n" +
            "2026-12-02,B,COD,2,$paidTok\r\n"

        val file = File(tempFolder.root, "utf16.csv")
        Files.write(file.toPath(), csv.toByteArray(Charsets.UTF_16LE))

        val trial = TrialRegisterReader.read(file.toPath(), device)
        assertEquals(TrialHistory.Found(latestIssuedAt = issuedAt, count = 1), trial)

        val paid = PaidRegisterReader.read(file.toPath(), device)
        assertEquals(PaidHistory.Loaded(latestPaidExpiresAt = expiresAt, hasLifetime = false), paid)
    }

    @Test
    fun readers_handleAdversarialRepeatedPrefixesAndDotsLinearly() {
        val expiresAt = Instant.parse("2027-01-15T00:00:00Z")
        val paidTok = fakeToken("""{"plan":"monthly","deviceId":"$device","expiresAt":"$expiresAt"}""")
        val prefix = TrialRegisterReader.TOKEN_PREFIX
        // Sem segundo ponto, ou milhares de pontos: antes disparava backtracking quadrático no regex.
        val adversarial = buildString {
            repeat(2_000) { append(prefix) }
            append('.')
            repeat(2_000) { append("a.") }
            append(' ')
            append(paidTok)
            append('\n')
        }
        val file = File(tempFolder.root, "adversarial.csv")
        file.writeText(adversarial, Charsets.UTF_8)

        val paid = PaidRegisterReader.read(file.toPath(), device)
        assertEquals(PaidHistory.Loaded(latestPaidExpiresAt = expiresAt, hasLifetime = false), paid)

        val trial = TrialRegisterReader.read(file.toPath(), device)
        assertEquals(TrialHistory.None, trial)
    }

    @Test
    fun tokenScanner_findsValidTokenNestedAfterInvalidPrefixDotSequence() {
        val prefix = TrialRegisterReader.TOKEN_PREFIX
        val good = "$prefix.validPayload.validSig"
        val line = "$prefix.$good"
        val found = mutableListOf<String>()
        TrialRegisterReader.forEachTokenInLine(line, 16_384) { found.add(it) }
        assertTrue("deve encontrar o token válido mesmo após prefixo inválido", found.contains(good))
        assertFalse(found.any { it.isBlank() })
    }
}

package com.barberflow.licensetool

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

        // Em RegisterCsvReader, um candidato > 16.384 caracteres com TOKEN_PREFIX falha fechado no leitor pago
        // (sem backtracking) e é ignorado no leitor de teste grátis.
        val paid = PaidRegisterReader.read(file.toPath(), device)
        assertEquals(PaidHistory.Unreadable, paid)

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

    @Test
    fun readers_concurrentReadsAndExclusiveLockBehaveSafely() {
        val issuedAt = Instant.parse("2026-12-01T12:00:00Z")
        val expiresAt = Instant.parse("2026-12-31T12:00:00Z")
        val trialTok = fakeToken("""{"plan":"trial","deviceId":"$device","issuedAt":"$issuedAt"}""")
        val paidTok = fakeToken("""{"plan":"monthly","deviceId":"$device","expiresAt":"$expiresAt"}""")
        val file = File(tempFolder.root, "lock-readers.csv")
        file.writeText("x,$trialTok\nx,$paidTok\n", Charsets.UTF_8)

        val threads = 6
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<Throwable>()
        try {
            repeat(threads) { idx ->
                pool.submit {
                    ready.countDown()
                    try {
                        go.await(5, TimeUnit.SECONDS)
                        repeat(10) {
                            if (idx % 2 == 0) {
                                assertEquals(
                                    PaidHistory.Loaded(latestPaidExpiresAt = expiresAt, hasLifetime = false),
                                    PaidRegisterReader.read(file.toPath(), device),
                                )
                            } else {
                                assertEquals(
                                    TrialHistory.Found(latestIssuedAt = issuedAt, count = 1),
                                    TrialRegisterReader.read(file.toPath(), device),
                                )
                            }
                        }
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("erros em leituras concorrentes: $errors", errors.isEmpty())

        // Lock exclusivo externo na mesma JVM deve resultar em Unreadable / Unknown (não exceção escapando).
        FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertEquals(PaidHistory.Unreadable, PaidRegisterReader.read(file.toPath(), device))
                assertEquals(TrialHistory.Unknown, TrialRegisterReader.read(file.toPath(), device))
            }
        }
    }
}

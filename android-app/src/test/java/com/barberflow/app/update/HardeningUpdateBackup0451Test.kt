package com.barberflow.app.update

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.BackupValidationError
import com.barberflow.app.BackupValidationException
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HardeningUpdateBackup0451Test {
    private val keys = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()

    private val config: UpdateConfiguration
        get() = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keys.public.encoded),
        )

    private fun payload(): JSONObject = JSONObject()
        .put("packageName", "com.barberflow.app")
        .put("versionCode", 2)
        .put("versionName", "0.2.0")
        .put("issuedAt", 1000L)
        .put("expiresAt", 2000L)
        .put("downloadUrl", "https://updates.example.test/download/2")
        .put("sha256", "a".repeat(64))

    private fun signedRaw(rawJson: String): String {
        val bytes = rawJson.toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance("SHA256withECDSA")
            .apply { initSign(keys.private); update(bytes) }
            .sign()
        return JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(bytes))
            .put("signature", Base64.getEncoder().encodeToString(signature))
            .toString()
    }

    private fun malleateBase64TrailingBits(canonicalBase64: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val targetIdx = when {
            canonicalBase64.endsWith("==") -> canonicalBase64.length - 3
            canonicalBase64.endsWith("=") -> canonicalBase64.length - 2
            else -> error("Expected padded Base64: $canonicalBase64")
        }
        val charIdx = alphabet.indexOf(canonicalBase64[targetIdx])
        check(charIdx >= 0) { "Invalid Base64 char at $targetIdx" }
        val malleated = canonicalBase64.substring(0, targetIdx) +
            alphabet[charIdx xor 1] +
            canonicalBase64.substring(targetIdx + 1)
        assertNotEquals(canonicalBase64, malleated)
        assertArrayEquals(Base64.getDecoder().decode(canonicalBase64), Base64.getDecoder().decode(malleated))
        return malleated
    }

    private fun payloadWithRemainder(targetRemainder: Int): ByteArray {
        val base = payload().toString()
        val baseLen = base.toByteArray(Charsets.UTF_8).size
        val extraSpaces = (targetRemainder - (baseLen % 3) + 3) % 3
        val bytes = (base + " ".repeat(extraSpaces)).toByteArray(Charsets.UTF_8)
        assertEquals(targetRemainder, bytes.size % 3)
        return bytes
    }

    private fun signWithPadding(payloadBytes: ByteArray, expectedPadding: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        repeat(256) {
            signer.initSign(keys.private)
            signer.update(payloadBytes)
            val encoded = Base64.getEncoder().encodeToString(signer.sign())
            val padding = when {
                encoded.endsWith("==") -> "=="
                encoded.endsWith("=") -> "="
                else -> ""
            }
            if (padding == expectedPadding) return encoded
        }
        error("Could not generate ECDSA signature with padding '$expectedPadding'")
    }

    private fun rejectsSecurity(block: () -> Unit) {
        try {
            block()
            fail("Expected security rejection")
        } catch (e: IllegalArgumentException) {
            assertFalse("Esperava rejeição de segurança, não erro de validade", e is UpdateManifestValidityException)
            assertEquals("Update manifest rejected", e.message)
        }
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test(timeout = 30_000)
    fun formatDownloadProgress_avoidsOverflowNearLongMaxValue() {
        assertEquals("Baixando…" to null, formatDownloadProgress(10L, null))
        assertEquals("Baixando…" to null, formatDownloadProgress(10L, 0L))
        assertEquals("Baixando…" to null, formatDownloadProgress(10L, -1L))
        assertEquals("Baixando…" to null, formatDownloadProgress(10L, Long.MIN_VALUE))

        assertEquals("Baixando… 42%" to 0.42f, formatDownloadProgress(42L, 100L))
        assertEquals("Baixando… 0%" to 0f, formatDownloadProgress(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals("Baixando… 0%" to 0f, formatDownloadProgress(Long.MAX_VALUE / 100L, Long.MAX_VALUE))
        assertEquals("Baixando… 1%" to 0.01f, formatDownloadProgress(Long.MAX_VALUE / 100L + 1L, Long.MAX_VALUE))
        assertEquals("Baixando… 49%" to 0.49f, formatDownloadProgress(Long.MAX_VALUE / 2L, Long.MAX_VALUE))
        assertEquals("Baixando… 100%" to 1f, formatDownloadProgress(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals("Baixando… 100%" to 1f, formatDownloadProgress(Long.MAX_VALUE, Long.MAX_VALUE - 1L))
    }

    @Test(timeout = 30_000)
    fun updateVerifier_requiresCanonicalBase64ForPublicKeyPayloadAndSignature() {
        val canonicalPub = Base64.getEncoder().encodeToString(keys.public.encoded)
        assertTrue(canonicalPub.endsWith("=="))
        assertEquals(canonicalPub, UpdateConfiguration(config.manifestUrl, canonicalPub).publicKey)

        val unpaddedPub = canonicalPub.trimEnd('=')
        assertArrayEquals(keys.public.encoded, Base64.getDecoder().decode(unpaddedPub))
        listOfNotNull(
            malleateBase64TrailingBits(canonicalPub),
            unpaddedPub,
            " $canonicalPub",
            "$canonicalPub ",
            "${canonicalPub.take(8)} ${canonicalPub.drop(8)}",
            "${canonicalPub.take(8)}\n${canonicalPub.drop(8)}",
            "${canonicalPub.take(8)}\r\n${canonicalPub.drop(8)}",
            "${canonicalPub.dropLast(1)}A",
            "$canonicalPub=",
            canonicalPub.replace('+', '-').replace('/', '_').takeIf { it != canonicalPub },
        ).forEach { badPub ->
            rejects { UpdateConfiguration(config.manifestUrl, badPub) }
        }

        val verifier = UpdateVerifier(config)
        for ((rem, expectedPadding) in listOf(1 to "==", 2 to "=")) {
            val payloadBytes = payloadWithRemainder(rem)
            val payloadB64 = Base64.getEncoder().encodeToString(payloadBytes)
            assertTrue(payloadB64.endsWith(expectedPadding))
            val sigB64 = signWithPadding(payloadBytes, expectedPadding)

            val validEnvelope = JSONObject().put("payload", payloadB64).put("signature", sigB64).toString()
            assertEquals(2, verifier.verify(validEnvelope, "com.barberflow.app", 1, 1500)?.versionCode)

            val unpaddedPayload = payloadB64.trimEnd('=')
            assertArrayEquals(payloadBytes, Base64.getDecoder().decode(unpaddedPayload))
            listOf(
                malleateBase64TrailingBits(payloadB64),
                unpaddedPayload,
                " $payloadB64",
                "$payloadB64 ",
                "${payloadB64.take(8)} ${payloadB64.drop(8)}",
                "${payloadB64.take(8)}\n${payloadB64.drop(8)}",
                "${payloadB64.take(8)}\r\n${payloadB64.drop(8)}",
                "$payloadB64=",
            ).forEach { badPayload ->
                val badEnvelope = JSONObject().put("payload", badPayload).put("signature", sigB64).toString()
                rejectsSecurity { verifier.verify(badEnvelope, "com.barberflow.app", 1, 1500) }
            }

            val unpaddedSig = sigB64.trimEnd('=')
            assertArrayEquals(Base64.getDecoder().decode(sigB64), Base64.getDecoder().decode(unpaddedSig))
            listOf(
                malleateBase64TrailingBits(sigB64),
                unpaddedSig,
                " $sigB64",
                "$sigB64 ",
                "${sigB64.take(8)} ${sigB64.drop(8)}",
                "${sigB64.take(8)}\n${sigB64.drop(8)}",
                "${sigB64.take(8)}\r\n${sigB64.drop(8)}",
                "$sigB64=",
            ).forEach { badSig ->
                val badEnvelope = JSONObject().put("payload", payloadB64).put("signature", badSig).toString()
                rejectsSecurity { verifier.verify(badEnvelope, "com.barberflow.app", 1, 1500) }
            }
        }
    }

    @Test(timeout = 30_000)
    fun updateVerifier_rejectsUnpairedSurrogatesAndPreservesValidPairs() {
        val invalidJsonStrings = listOf(
            "\"\\uD800\"",
            "\"\\uDBFF\"",
            "\"\\uD800a\"",
            "\"\\uD800\\uD800\"",
            "\"\\uD800\\u0041\"",
            "\"\\uD800\\uD83D\\uDE00\"",
            "\"\\uD800\\n\"",
            "\"\\uDC00\"",
            "\"\\uDFFF\"",
            "\"a\\uDC00\"",
            "\"\\uDE00\\uD83D\"",
            "\"\\uD83D" + '\uDE00' + "\"",
            "\"" + '\uD83D' + "\\uDE00\"",
            "\"" + '\uD800' + "\"",
            "\"" + '\uD800' + "a\"",
            "\"" + '\uDC00' + "\"",
            "\"a" + '\uDC00' + "\"",
            "\"" + '\uDE00' + '\uD83D' + "\"",
            "\"" + '\uD800',
        )
        for (raw in invalidJsonStrings) {
            rejects { parseStrictFlatJsonObject("{\"v\":$raw}") }
            if (raw.endsWith('"')) {
                rejects { parseStrictFlatJsonObject("{$raw:1}") }
            }
        }

        val parsed = parseStrictFlatJsonObject(
            "{\"escaped\":\"\\uD83D\\uDE00\",\"literal\":\"😀\",\"min\":\"\\uD800\\uDC00\",\"max\":\"\\uDBFF\\uDFFF\",\"\\uD83D\\uDE00\":\"ok\",\"before\":\"\\uD7FF\",\"after\":\"\\uE000\"}",
        )
        assertEquals("😀", parsed["escaped"])
        assertEquals("😀", parsed["literal"])
        assertEquals("\uD800\uDC00", parsed["min"])
        assertEquals("\uDBFF\uDFFF", parsed["max"])
        assertEquals("ok", parsed["😀"])
        assertEquals("\uD7FF", parsed["before"])
        assertEquals("\uE000", parsed["after"])

        val verifier = UpdateVerifier(config)
        val highInPayload =
            """{"packageName":"com.barberflow.app","versionCode":2,"versionName":"0.2.0","issuedAt":1000,"expiresAt":2000,"downloadUrl":"https://updates.example.test/\uD800","sha256":"${"a".repeat(64)}"}"""
        rejectsSecurity { verifier.verify(signedRaw(highInPayload), "com.barberflow.app", 1, 1500) }

        val lowInPayload =
            """{"packageName":"com.barberflow.app","versionCode":2,"versionName":"0.2.0","issuedAt":1000,"expiresAt":2000,"downloadUrl":"https://updates.example.test/\uDC00","sha256":"${"a".repeat(64)}"}"""
        rejectsSecurity { verifier.verify(signedRaw(lowInPayload), "com.barberflow.app", 1, 1500) }
    }

    @Test(timeout = 30_000)
    fun localDataTransfer_rejectsNulAndUnpairedSurrogatesWithoutModifyingExistingData() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val baseNow = 1_700_000_000_000L
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-1",
                    name = "Maria Teste",
                    phone = "11900000001",
                    createdAt = baseNow - 60_000L,
                ),
            )
            val transfer = LocalDataTransfer(db, now = { baseNow })
            val validJson = transfer.exportJson()
            assertTrue(validJson.contains("\"Maria Teste\""))

            val invalidFragments = listOf(
                "\\u0000",
                "Maria\\u0000Teste",
                "Maria\u0000Teste",
                "\\uD800",
                "\\uDBFF",
                "Maria\\uD800x",
                "\\uD800\\u0041",
                "\\uD800\\uD800",
                "\\uDC00",
                "\\uDFFF",
                "a\\uDC00",
                "\\uDE00\\uD83D",
                "\uD800",
                "\uDC00",
            )
            for (fragment in invalidFragments) {
                val mutated = validJson.replace("\"Maria Teste\"", "\"$fragment\"")
                assertNotEquals(validJson, mutated)
                val err = runCatching { transfer.restoreJson(mutated) }.exceptionOrNull() as? BackupValidationException
                if (err == null || err.error != BackupValidationError.CORRUPTED_DATA) {
                    fail("Esperava CORRUPTED_DATA para fragmento '$fragment', veio: $err")
                }
                assertEquals("Maria Teste", db.dao().client("cli-1")?.name)
            }

            // Controle: par substituto UTF-16 válido (emoji) continua aceito e preservado.
            val validEmojiJson = validJson.replace("\"Maria Teste\"", "\"Maria \\uD83C\\uDF7B\"")
            transfer.restoreJson(validEmojiJson)
            assertEquals("Maria \uD83C\uDF7B", db.dao().client("cli-1")?.name)
        } finally {
            db.close()
        }
    }
}

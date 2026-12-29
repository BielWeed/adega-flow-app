package com.barberflow.licensetool

import java.io.File
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.time.Instant
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateVaultCanonical0451Test {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val fixedNow: Instant = Instant.parse("2026-12-27T16:00:00Z")
    private val adegaPackage = "com.adegaflow.app"
    private val releaseUrl = "https://updates.example.test/adega-0.4.51.apk"

    private fun envelope(payload: String, signature: String): String =
        """{"payload":${SimpleJson.escapeString(payload)},"signature":${SimpleJson.escapeString(signature)}}"""

    private fun malleateBase64TrailingBits(canonicalBase64: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val targetIdx = when {
            canonicalBase64.endsWith("==") -> canonicalBase64.length - 3
            canonicalBase64.endsWith("=") -> canonicalBase64.length - 2
            else -> error("Base64 sem padding: $canonicalBase64")
        }
        val charIdx = alphabet.indexOf(canonicalBase64[targetIdx])
        check(charIdx >= 0) { "Caractere Base64 inválido em $targetIdx" }
        val malleated = canonicalBase64.substring(0, targetIdx) +
            alphabet[charIdx xor 1] +
            canonicalBase64.substring(targetIdx + 1)
        assertNotEquals(canonicalBase64, malleated)
        assertArrayEquals(Base64.getDecoder().decode(canonicalBase64), Base64.getDecoder().decode(malleated))
        return malleated
    }

    private fun jsonBytesWithRemainder(baseJson: String, targetRemainder: Int): ByteArray {
        val baseLen = baseJson.toByteArray(Charsets.UTF_8).size
        val extraSpaces = (targetRemainder - (baseLen % 3) + 3) % 3
        val bytes = (baseJson + " ".repeat(extraSpaces)).toByteArray(Charsets.UTF_8)
        assertEquals(targetRemainder, bytes.size % 3)
        return bytes
    }

    private fun signWithPadding(
        privateKey: ECPrivateKey,
        payloadBytes: ByteArray,
        expectedPadding: String,
    ): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        repeat(256) {
            signer.initSign(privateKey)
            signer.update(payloadBytes)
            val encoded = Base64.getEncoder().encodeToString(signer.sign())
            val padding = when {
                encoded.endsWith("==") -> "=="
                encoded.endsWith("=") -> "="
                else -> ""
            }
            if (padding == expectedPadding) return encoded
        }
        error("Não foi possível gerar assinatura ECDSA com padding '$expectedPadding'")
    }

    @Test(timeout = 30_000)
    fun canonicalBase64_acceptedForValidManifestAndRejectedOnTrailingBitsUnpaddedOrWhitespace() {
        val vaultDir = File(tempFolder.root, "cofre-base64-canonical-0451")
        val vault = UpdateKeyVault(vaultDir)
        val publicBase64 = vault.create()
        val privateKey = vault.loadPrivateKey()
        val publicKey = vault.loadPublicKey(privateKey)

        assertTrue(publicBase64.endsWith("=="))
        assertArrayEquals(publicKey.encoded, UpdateManifestValidator.parsePublicKey(publicBase64).encoded)

        val unpaddedPub = publicBase64.trimEnd('=')
        assertArrayEquals(publicKey.encoded, Base64.getDecoder().decode(unpaddedPub))
        val badPublicKeys = listOf(
            malleateBase64TrailingBits(publicBase64),
            unpaddedPub,
            " $publicBase64",
            "$publicBase64 ",
            "${publicBase64.take(8)} ${publicBase64.drop(8)}",
            "${publicBase64.take(8)}\n${publicBase64.drop(8)}",
            "${publicBase64.take(8)}\r\n${publicBase64.drop(8)}",
            "${publicBase64.dropLast(1)}A",
            "$publicBase64=",
        )
        for (badKey in badPublicKeys) {
            assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.parsePublicKey(badKey)
            }
        }

        val baseJson =
            """{"packageName":"$adegaPackage","versionCode":73,"versionName":"0.4.51","issuedAt":1000,"expiresAt":2000,"downloadUrl":"$releaseUrl","sha256":"${"a".repeat(64)}"}"""

        for ((rem, expectedPadding) in listOf(1 to "==", 2 to "=")) {
            val payloadBytes = jsonBytesWithRemainder(baseJson, rem)
            val payloadB64 = Base64.getEncoder().encodeToString(payloadBytes)
            assertTrue(payloadB64.endsWith(expectedPadding))
            val sigB64 = signWithPadding(privateKey, payloadBytes, expectedPadding)

            val verified = UpdateManifestValidator.verifyEnvelope(
                envelope = envelope(payload = payloadB64, signature = sigB64),
                expectedPackageName = adegaPackage,
                publicKeyBase64 = publicBase64,
                nowMs = 1500L,
            )
            assertEquals(73, verified.versionCode)

            for (badPayload in listOf(
                malleateBase64TrailingBits(payloadB64),
                payloadB64.trimEnd('='),
                " $payloadB64",
                "${payloadB64.take(8)}\n${payloadB64.drop(8)}",
                "$payloadB64=",
            )) {
                val err = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyEnvelope(
                        envelope = envelope(payload = badPayload, signature = sigB64),
                        expectedPackageName = adegaPackage,
                        publicKeyBase64 = publicBase64,
                        nowMs = 1500L,
                    )
                }
                assertEquals("Campo 'payload' em Base64 inválido no manifesto.", err.message)
                assertNull(err.cause)
            }

            for (badSig in listOf(
                malleateBase64TrailingBits(sigB64),
                sigB64.trimEnd('='),
                " $sigB64",
                "${sigB64.take(8)}\r\n${sigB64.drop(8)}",
                "$sigB64=",
            )) {
                val err = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyEnvelope(
                        envelope = envelope(payload = payloadB64, signature = badSig),
                        expectedPackageName = adegaPackage,
                        publicKeyBase64 = publicBase64,
                        nowMs = 1500L,
                    )
                }
                assertEquals("Campo 'signature' em Base64 inválido no manifesto.", err.message)
                assertNull(err.cause)
            }
        }
    }

    @Test(timeout = 30_000)
    fun updateKeyVault_loadPublicKeyAcceptsCanonicalAndRejectsTrailingBitsOrUnpaddedWithoutLeakingEnglish() {
        val vaultDir = File(tempFolder.root, "cofre-vault-canonical-pub-0451")
        val vault = UpdateKeyVault(vaultDir)
        val publicBase64 = vault.create()
        assertTrue(publicBase64.endsWith("=="))

        val loaded = vault.loadPublicKey()
        assertEquals(publicBase64, Base64.getEncoder().encodeToString(loaded.encoded))

        val publicKeyFile = File(vaultDir, UpdateKeyVault.PUBLIC_KEY_FILE)
        for (badKey in listOf(
            malleateBase64TrailingBits(publicBase64),
            publicBase64.trimEnd('='),
            "${publicBase64.take(8)} ${publicBase64.drop(8)}",
        )) {
            publicKeyFile.writeText(badKey, Charsets.UTF_8)
            val err = assertThrows(IllegalStateException::class.java) {
                vault.loadPublicKey()
            }
            assertTrue(
                "esperava mensagem com 'X.509 SPKI em base64', veio: ${err.message}",
                err.message!!.contains("X.509 SPKI em base64"),
            )
            assertFalse(
                "não deve vazar inglês do JDK: ${err.message}",
                err.message!!.contains("Illegal base64", ignoreCase = true),
            )
            assertNull("não deve expor causa crua do JDK", err.cause)
        }
    }

    @Test(timeout = 30_000)
    fun parseStrictObject_rejectsUnpairedSurrogatesInKeysAndValuesAndPreservesValidPairs() {
        val invalidJsonStrings = listOf(
            "\"\\uD800\"",
            "\"\\uDBFF\"",
            "\"\\uD800a\"",
            "\"\\uD800\\uD800\"",
            "\"\\uD800\\u0041\"",
            "\"\\uD800\\uD83D\\uDE00\"",
            "\"\\uD800\\n\"",
            "\"\\uD800\\uDE\"",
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
        )
        for (raw in invalidJsonStrings) {
            assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.parseStrictObject("{\"v\":$raw}")
            }
            assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.parseStrictObject("{$raw:1}")
            }
        }

        val parsed = UpdateManifestValidator.parseStrictObject(
            "{\"escaped\":\"\\uD83D\\uDE00\",\"literal\":\"😀\",\"min\":\"\\uD800\\uDC00\",\"max\":\"\\uDBFF\\uDFFF\",\"\\uD83D\\uDE00\":\"ok\",\"escapedBackslash\":\"\\\\uD800\",\"before\":\"\\uD7FF\",\"after\":\"\\uE000\"}",
        )
        assertEquals("😀", parsed["escaped"])
        assertEquals("😀", parsed["literal"])
        assertEquals("\uD800\uDC00", parsed["min"])
        assertEquals("\uDBFF\uDFFF", parsed["max"])
        assertEquals("ok", parsed["😀"])
        assertEquals("\\uD800", parsed["escapedBackslash"])
        assertEquals("\uD7FF", parsed["before"])
        assertEquals("\uE000", parsed["after"])
    }

    @Test(timeout = 30_000)
    fun readOutputMetadata_rejectsUnpairedSurrogates() {
        val vaultDir = File(tempFolder.root, "cofre-meta-0451")
        val releaseDir = File(tempFolder.root, "release-meta-0451").apply { mkdirs() }
        val vault = UpdateKeyVault(vaultDir)
        vault.create()
        val publisher = UpdateManifestPublisher(vault, clock = { fixedNow })

        val apk = File(releaseDir, "adega-0.4.51.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val metadata = File(releaseDir, "output-metadata.json").apply {
            writeText(
                """{"applicationId":"$adegaPackage","elements":[{"outputFile":"adega-0.4.51.apk","versionCode":73,"versionName":"0.4.51","extra":"\uD800"}]}""",
                Charsets.UTF_8,
            )
        }
        val err = assertThrows(IllegalArgumentException::class.java) {
            publisher.readOutputMetadata(metadata, apk)
        }
        assertTrue("esperava mensagem de metadata inválido, veio: ${err.message}", err.message!!.contains("output-metadata.json inválido"))
    }
}

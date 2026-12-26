package com.barberflow.app.update

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateVerifierTest {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val config get() = UpdateConfiguration("https://updates.example.test/manifest.json", Base64.getEncoder().encodeToString(keys.public.encoded))
    private fun payload() = JSONObject().put("packageName", "com.barberflow.app").put("versionCode", 2)
        .put("versionName", "0.2.0").put("issuedAt", 1000L).put("expiresAt", 2000L)
        .put("downloadUrl", "https://updates.example.test/download/2").put("sha256", "a".repeat(64))
    private fun signed(value: JSONObject): String {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(bytes) }.sign()
        return JSONObject().put("payload", Base64.getEncoder().encodeToString(bytes))
            .put("signature", Base64.getEncoder().encodeToString(signature)).toString()
    }
    private fun verify(value: JSONObject, version: Int = 1) = UpdateVerifier(config).verify(signed(value), "com.barberflow.app", version, 1500)
    private fun rejectsSecurity(block: () -> Unit) {
        try {
            block()
            fail("Expected security rejection")
        } catch (e: IllegalArgumentException) {
            assertFalse("Esperava rejeição de segurança, não erro de validade", e is UpdateManifestValidityException)
            assertEquals("Update manifest rejected", e.message)
        }
    }
    private fun rejectsValidity(block: () -> Unit) {
        try {
            block()
            fail("Expected validity exception")
        } catch (_: UpdateManifestValidityException) {
        }
    }
    private fun rejects(block: () -> Unit) { try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) { } }
    @Test(timeout = 30_000) fun signedNewVersionAcceptedAndCurrentVersionIsNotAnUpdate() {
        assertEquals(2, verify(payload())?.versionCode)
        assertNull(verify(payload(), 2))
        assertNull(verify(payload(), 3))
    }
    @Test(timeout = 30_000) fun signatureAndPackageMustMatch() {
        val envelope = JSONObject(signed(payload())).put("signature", Base64.getEncoder().encodeToString(ByteArray(70)))
        rejectsSecurity { UpdateVerifier(config).verify(envelope.toString(), "com.barberflow.app", 1, 1500) }
        rejectsSecurity { verify(payload().put("packageName", "another.app")) }
    }
    @Test(timeout = 30_000) fun expiredOrFutureValidManifestThrowsValidityException() {
        rejectsValidity { verify(payload().put("expiresAt", 1500L)) }
        rejectsValidity { verify(payload().put("expiresAt", 1499L)) }
        rejectsValidity { verify(payload().put("issuedAt", 1501L).put("expiresAt", 2000L)) }
    }
    @Test(timeout = 30_000) fun expiredManifestWithBadSignatureOrInvalidFieldsStillRejectedAsSecurity() {
        val expiredPayload = payload().put("expiresAt", 1200L)
        val tampered = JSONObject(signed(expiredPayload)).put("signature", Base64.getEncoder().encodeToString(ByteArray(70)))
        rejectsSecurity { UpdateVerifier(config).verify(tampered.toString(), "com.barberflow.app", 1, 1500) }
        rejectsSecurity { verify(expiredPayload.put("packageName", "another.app")) }
        rejectsSecurity { verify(payload().put("issuedAt", 2000L).put("expiresAt", 2000L)) }
        rejectsSecurity { verify(payload().put("issuedAt", -1L).put("expiresAt", 2000L)) }
    }
    @Test(timeout = 30_000) fun validityUpTo180DaysAcceptedAndOver180DaysRejectedAsSecurity() {
        val maxWindow = 1000L + 180L * 86_400_000L
        assertEquals(2, verify(payload().put("expiresAt", maxWindow))?.versionCode)
        rejectsSecurity { verify(payload().put("expiresAt", maxWindow + 1L)) }
        rejectsSecurity { verify(payload().put("expiresAt", 1000L + 181L * 86_400_000L)) }
    }
    @Test(timeout = 30_000) fun downloadUrlOnAnotherHttpsHostIsAccepted() {
        val githubUrl = "https://github.com/barberflow/releases/releases/download/v0.2.0/barberflow.apk"
        val cdnUrl = "https://objects.githubusercontent.com/github-production-release-asset/barberflow.apk"
        assertEquals(githubUrl, verify(payload().put("downloadUrl", githubUrl))?.downloadUrl)
        assertEquals(cdnUrl, verify(payload().put("downloadUrl", cdnUrl))?.downloadUrl)
    }
    @Test(timeout = 30_000) fun downloadUrlStillRequiresStandardHttps() {
        listOf("http://updates.example.test/app", "http://github.com/org/repo/app.apk", "https://updates.example.test:444/app",
            "https://user@updates.example.test/app", "https://updates.example.test/app#frag", "javascript:alert(1)").forEach {
            rejects { verify(payload().put("downloadUrl", it)) }
        }
    }
    @Test(timeout = 30_000) fun strictTypesLengthsAndFieldsRejected() {
        rejects { verify(payload().put("versionCode", "2")) }
        rejects { verify(payload().put("sha256", "oops")) }
        rejects { verify(payload().put("versionName", "bad\nversion")) }
        rejects { verify(payload().put("unexpected", true)) }
        rejects { UpdateVerifier(config).verify("x".repeat(16385), "com.barberflow.app", 1, 1500) }
    }
    @Test(timeout = 30_000) fun configurationRequiresHttpsAndPinnedP256PublicKey() {
        rejects { UpdateConfiguration("http://updates.example.test/a", config.publicKey) }
        rejects { UpdateConfiguration("https://user@updates.example.test/a", config.publicKey) }
        rejects { UpdateConfiguration("https://user%40evil.test@updates.example.test/a", config.publicKey) }
        rejects { UpdateConfiguration("https://updates.example.test/a#", config.publicKey) }
        rejects { UpdateConfiguration("https://updates.example.test/a#frag", config.publicKey) }
        rejects { UpdateConfiguration(config.manifestUrl, "not a key") }
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
        rejects { UpdateConfiguration(config.manifestUrl, Base64.getEncoder().encodeToString(other.public.encoded)) }
    }

    @Test(timeout = 30_000) fun issuedAtZeroAndStrictJsonViolationsAreRejectedAsSecurity() {
        rejectsSecurity { verify(payload().put("issuedAt", 0L).put("expiresAt", 2000L)) }

        val validPayloadBytes = payload().toString().toByteArray(Charsets.UTF_8)
        val validSig = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(validPayloadBytes) }.sign()
        val payloadB64 = Base64.getEncoder().encodeToString(validPayloadBytes)
        val sigB64 = Base64.getEncoder().encodeToString(validSig)

        val dupOuter = """{"payload":"$payloadB64","payload":"$payloadB64","signature":"$sigB64"}"""
        rejectsSecurity { UpdateVerifier(config).verify(dupOuter, "com.barberflow.app", 1, 1500) }

        val trailingOuter = """{"payload":"$payloadB64","signature":"$sigB64"} trailing"""
        rejectsSecurity { UpdateVerifier(config).verify(trailingOuter, "com.barberflow.app", 1, 1500) }

        val dupPayloadJson = payload().toString().dropLast(1) + ""","versionCode":2}"""
        val dupPayloadBytes = dupPayloadJson.toByteArray(Charsets.UTF_8)
        val dupPayloadSig = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(dupPayloadBytes) }.sign()
        val dupPayloadEnvelope = JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(dupPayloadBytes))
            .put("signature", Base64.getEncoder().encodeToString(dupPayloadSig))
            .toString()
        rejectsSecurity { UpdateVerifier(config).verify(dupPayloadEnvelope, "com.barberflow.app", 1, 1500) }

        val trailingPayloadBytes = (payload().toString() + " {}").toByteArray(Charsets.UTF_8)
        val trailingPayloadSig = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(trailingPayloadBytes) }.sign()
        val trailingPayloadEnvelope = JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(trailingPayloadBytes))
            .put("signature", Base64.getEncoder().encodeToString(trailingPayloadSig))
            .toString()
        rejectsSecurity { UpdateVerifier(config).verify(trailingPayloadEnvelope, "com.barberflow.app", 1, 1500) }

        val badJsonPayloads = listOf(
            payload().toString().replace(""""versionName":"0.2.0"""", """"versionName":"0.\u+070""""),
            payload().toString().replace(""""versionName":"0.2.0"""", """"versionName":"0.\u-001""""),
            payload().toString().replace(""""versionCode":2""", """"versionCode":2.0"""),
            payload().toString().replace(""""versionCode":2""", """"versionCode":02"""),
        )
        for (raw in badJsonPayloads) {
            val rawBytes = raw.toByteArray(Charsets.UTF_8)
            val rawSig = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(rawBytes) }.sign()
            val env = JSONObject()
                .put("payload", Base64.getEncoder().encodeToString(rawBytes))
                .put("signature", Base64.getEncoder().encodeToString(rawSig))
                .toString()
            rejectsSecurity { UpdateVerifier(config).verify(env, "com.barberflow.app", 1, 1500) }
        }
    }

    @Test(timeout = 30_000) fun payloadLimit8192AndDerSignatureLengthBoundariesAreEnforced() {
        val basePayload = payload().toString()
        val maxPayload = basePayload + " ".repeat(8192 - basePayload.toByteArray(Charsets.UTF_8).size)
        val maxBytes = maxPayload.toByteArray(Charsets.UTF_8)
        assertEquals(8192, maxBytes.size)
        val maxSig = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(maxBytes) }.sign()
        val maxEnvelope = JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(maxBytes))
            .put("signature", Base64.getEncoder().encodeToString(maxSig))
            .toString()
        assertTrue(maxEnvelope.toByteArray(Charsets.UTF_8).size <= UpdateVerifier.MAX_BYTES)
        assertEquals(2, UpdateVerifier(config).verify(maxEnvelope, "com.barberflow.app", 1, 1500)?.versionCode)

        val oversizedBytes = (maxPayload + " ").toByteArray(Charsets.UTF_8)
        assertEquals(8193, oversizedBytes.size)
        val oversizedSig = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(oversizedBytes) }.sign()
        val oversizedEnvelope = JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(oversizedBytes))
            .put("signature", Base64.getEncoder().encodeToString(oversizedSig))
            .toString()
        assertTrue(oversizedEnvelope.toByteArray(Charsets.UTF_8).size <= UpdateVerifier.MAX_BYTES)
        rejectsSecurity { UpdateVerifier(config).verify(oversizedEnvelope, "com.barberflow.app", 1, 1500) }

        val validEnvelope = signed(payload())
        for (badSigLength in listOf(7, 73)) {
            val badEnvelope = JSONObject(validEnvelope)
                .put("signature", Base64.getEncoder().encodeToString(ByteArray(badSigLength)))
                .toString()
            rejectsSecurity { UpdateVerifier(config).verify(badEnvelope, "com.barberflow.app", 1, 1500) }
        }
    }

    @Test(timeout = 30_000) fun issuedAtEqualToNowIsAcceptedAndIssuedAtAfterExpiresAtIsSecurityRejection() {
        assertEquals(2, verify(payload().put("issuedAt", 1500L).put("expiresAt", 2000L))?.versionCode)
        rejectsSecurity { verify(payload().put("issuedAt", 2001L).put("expiresAt", 2000L)) }
    }
}

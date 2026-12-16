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
    private fun rejects(block: () -> Unit) { try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) { } }
    @Test(timeout = 30_000) fun signedNewVersionAcceptedAndCurrentVersionIsNotAnUpdate() {
        assertEquals(2, verify(payload())?.versionCode)
        assertNull(verify(payload(), 2))
        assertNull(verify(payload(), 3))
    }
    @Test(timeout = 30_000) fun signatureAndPackageMustMatch() {
        val envelope = JSONObject(signed(payload())).put("signature", Base64.getEncoder().encodeToString(ByteArray(70)))
        rejects { UpdateVerifier(config).verify(envelope.toString(), "com.barberflow.app", 1, 1500) }
        rejects { verify(payload().put("packageName", "another.app")) }
    }
    @Test(timeout = 30_000) fun expiredFutureAndExcessiveValidityRejected() {
        rejects { verify(payload().put("expiresAt", 1500)) }
        rejects { verify(payload().put("issuedAt", 1501)) }
        rejects { verify(payload().put("expiresAt", 1000L + 32L * 86400000)) }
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
        rejects { UpdateConfiguration(config.manifestUrl, "not a key") }
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
        rejects { UpdateConfiguration(config.manifestUrl, Base64.getEncoder().encodeToString(other.public.encoded)) }
    }
}

package com.barberflow.app.account

import com.barberflow.app.licensing.LicenseVerifier
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AccountControllerTest {
    private val config = CommercialConfig("https://example.supabase.co", "sb_publishable_test_public")
    private val user = "11111111-1111-4111-8111-111111111111"
    private val otherUser = "22222222-2222-4222-8222-222222222222"
    private val business = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val device = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val instant = Instant.parse("2026-09-16T03:00:00Z")
    private var clock = AccountTime(instant.toEpochMilli(), 100_000, 5)
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val verifier = LicenseVerifier(mapOf("fixture" to pair.public))
    private class Memory : AccountStorage {
        var value: String? = null
        var broken = false
        override fun read() = value
        override fun write(value: String) { if (broken) throw AccountStorageException(); this.value = value }
        override fun clear() { if (broken) throw AccountStorageException(); value = null }
    }
    private val storage = Memory()
    private val calls = mutableListOf<ApiRequest>()
    private var handler: (ApiRequest) -> ApiReply = { request ->
        when {
            request.url.contains("grant_type=") -> auth()
            request.url.endsWith("/signup") -> ApiReply(200, JSONObject().put("id", user).toString())
            request.url.endsWith("/recover_business") -> ApiReply(200, """{"found":false}""")
            request.url.endsWith("/register_business") -> ApiReply(200, """{"business_id":"$business","device_id":"$device"}""")
            request.url.endsWith("/activate_trial") -> ApiReply(200, "{}")
            request.url.endsWith("/license-cache") -> ApiReply(200, JSONObject().put("token", signed()).put("claims", JSONObject().put("plan", "fake unsigned")).toString())
            request.url.endsWith("/logout") -> ApiReply(204, "")
            request.url.endsWith("/checkout") -> ApiReply(409, """{"state":"uncertain"}""")
            else -> error("Unexpected API path")
        }
    }
    private fun controller(withConfig: CommercialConfig = config) = AccountController(withConfig,
        CommercialApi(withConfig, CommercialTransport { calls += it; handler(it) }) { clock.wallMillis }, storage, verifier, "a".repeat(64)) { clock }
    private fun auth(id: String = user, refresh: String = "refresh-secret") = ApiReply(200,
        JSONObject().put("access_token", "access-secret").put("refresh_token", refresh).put("expires_in", 3600)
            .put("user", JSONObject().put("id", id).put("email", "owner@example.test")).toString())
    private fun signed(plan: String = "trial", bind: String = business, bindDevice: String = device): String {
        val body = JSONObject().put("version", 1).put("licenseId", "33333333-3333-4333-8333-333333333333")
            .put("businessId", bind).put("deviceId", bindDevice).put("plan", plan).put("status", if (plan == "trial") "trialing" else "active")
            .put("issuedAt", instant.minusSeconds(10).toString()).put("expiresAt", if (plan == "lifetime") JSONObject.NULL else instant.plusSeconds(7200).toString())
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val head = JSONObject().put("alg", "ES256").put("typ", "JWT").put("kid", "fixture")
        val message = "${encode(head.toString().toByteArray())}.${encode(body.toString().toByteArray())}"
        val signature = Signature.getInstance("SHA256withECDSAinP1363Format").apply { initSign(pair.private); update(message.toByteArray()) }.sign()
        return "$message.${encode(signature)}"
    }
    private suspend fun ready(controller: AccountController) { controller.initialize(); controller.signIn("owner@example.test", "password-not-stored"); controller.provisionAndActivate("Loja", "America/Sao_Paulo") }
    private suspend fun failure(block: suspend () -> Unit) { var threw = false; try { block() } catch (_: Exception) { threw = true }; assertTrue(threw) }

    @Test fun restartOfflineKeepsSignedCacheAndDoesNotCallNetwork() = runBlocking {
        val first = controller(); ready(first)
        assertTrue(first.view().automationAllowed)
        assertEquals("trial", first.view().plan)
        assertFalse(storage.value!!.contains("password-not-stored"))
        calls.clear(); handler = { error("offline") }
        clock = clock.copy(wallMillis = clock.wallMillis + 10_000, elapsedMillis = clock.elapsedMillis + 10_000)
        val second = controller(); second.initialize()
        assertTrue(second.view().automationAllowed)
        assertTrue(calls.isEmpty())
        failure { second.refreshLicense() }
        assertTrue(second.view().automationAllowed)
    }
    @Test fun rebootAndRollbackBlockFiniteLicenseWhileLifetimeSurvivesReboot() = runBlocking {
        val first = controller(); ready(first)
        clock = clock.copy(bootCount = 6, elapsedMillis = 100)
        assertFalse(first.view().automationAllowed); assertTrue(first.view().requiresOnline)
        clock = AccountTime(instant.toEpochMilli() - 301_000, 101_000, 5)
        assertFalse(first.view().automationAllowed)
        clock = AccountTime(instant.toEpochMilli(), 100_000, 5)
        val original = handler
        handler = { if (it.url.endsWith("/license-cache")) ApiReply(200, JSONObject().put("token", signed("lifetime")).toString()) else original(it) }
        first.refreshLicense()
        clock = clock.copy(bootCount = 7, elapsedMillis = 1)
        assertTrue(first.view().automationAllowed)
    }
    @Test fun elapsedClockPreventsSmallWallRollbackExtendingExpiry() = runBlocking {
        val first = controller(); ready(first)
        clock = clock.copy(wallMillis = clock.wallMillis - 1000, elapsedMillis = clock.elapsedMillis + 7_200_000)
        assertFalse(first.view().automationAllowed)
    }
    @Test fun signatureTamperingOrBindingMismatchNeverTrustUnsignedClaims() = runBlocking {
        val first = controller(); ready(first)
        for (token in listOf(signed(bind = otherUser), "invalid.token.signature")) {
            handler = { ApiReply(200, JSONObject().put("token", token).put("claims", JSONObject().put("plan", "lifetime")).toString()) }
            failure { first.refreshLicense() }
            assertFalse(first.view().automationAllowed)
        }
    }
    @Test fun registrationRetryUsesPersistedKeyAndRejectsChangedPayload() = runBlocking {
        val first = controller(); first.initialize(); first.signIn("owner@example.test", "password")
        val original = handler; var once = true
        handler = { if (it.url.endsWith("register_business") && once) { once = false; throw IllegalStateException("offline") } else original(it) }
        failure { first.provisionAndActivate("Loja", "America/Sao_Paulo") }
        assertTrue(first.view().pendingRegistration)
        val pending = JSONObject(calls.last().body).getString("p_request_key")
        val second = controller(); second.initialize()
        failure { second.provisionAndActivate("Outro", "America/Sao_Paulo") }
        second.provisionAndActivate("Loja", "America/Sao_Paulo")
        assertEquals(listOf(pending, pending), calls.filter { it.url.endsWith("register_business") }.map { JSONObject(it.body).getString("p_request_key") })
        assertTrue(second.view().automationAllowed)
    }
    @Test fun refreshRotatesAndPersistsSessionButRejectsDifferentUser() = runBlocking {
        val first = controller(); ready(first)
        val original = handler
        handler = { if (it.url.contains("grant_type=refresh_token")) auth(refresh = "rotated") else original(it) }
        clock = clock.copy(wallMillis = clock.wallMillis + 3_550_000, elapsedMillis = clock.elapsedMillis + 3_550_000)
        first.refreshLicense(); assertTrue(storage.value!!.contains("rotated"))
        handler = { if (it.url.contains("grant_type=refresh_token")) auth(otherUser) else original(it) }
        clock = clock.copy(wallMillis = clock.wallMillis + 3_550_000, elapsedMillis = clock.elapsedMillis + 3_550_000)
        failure { first.refreshLicense() }; assertFalse(first.view().signedIn); assertFalse(first.view().automationAllowed)
    }
    @Test fun logoutIsDurableBeforeNetworkFailureAndSameUserKeepsIdentity() = runBlocking {
        val first = controller(); ready(first)
        val original = handler
        handler = { if (it.url.endsWith("/logout")) { assertFalse(storage.value!!.contains("access-secret")); throw IllegalStateException("offline") } else original(it) }
        assertFalse(first.signOut())
        val second = controller(); second.initialize(); assertFalse(second.view().signedIn); assertFalse(second.view().automationAllowed)
        second.signIn("owner@example.test", "password"); assertTrue(second.view().hasBusiness)
        handler = { if (it.url.endsWith("/recover_business")) ApiReply(200, """{"found":false}""") else auth(otherUser) }
        second.signIn("different@example.test", "password"); assertFalse(second.view().hasBusiness)
    }
    @Test fun storageFailureBlocksGateAndOriginMismatchNeedsExplicitReset() = runBlocking {
        val first = controller(); ready(first)
        storage.broken = true
        failure { first.signOut() }; assertTrue(first.view().storageProblem); assertFalse(first.view().automationAllowed)
        storage.broken = false
        val second = controller(config.copy(url = "https://other.supabase.co")); second.initialize()
        assertTrue(second.view().storageProblem); assertFalse(second.view().automationAllowed)
        second.clearProtectedAccount(); assertFalse(second.view().storageProblem); assertNull(storage.value)
    }
    @Test fun signupWithoutSessionAndUnconfiguredInstallNeverAuthorize() = runBlocking {
        val first = controller(); first.initialize(); assertTrue(first.signUp("owner@example.test", "password")); assertFalse(first.view().signedIn)
        val second = controller(CommercialConfig("", "")); second.initialize(); assertFalse(second.view().configured); assertFalse(second.view().automationAllowed)
    }
    @Test fun checkoutRetriesPersistKeyAndRejectPlanChangeWhilePending() = runBlocking {
        val first = controller(); ready(first); first.checkout("monthly")
        val second = controller(); second.initialize(); second.checkout("monthly")
        failure { second.checkout("lifetime") }
        val keys = calls.filter { it.url.endsWith("/checkout") }.map { JSONObject(it.body).getString("key") }
        assertEquals(2, keys.size); assertEquals(keys[0], keys[1])
    }
    @Test fun missingLicenseInvalidatesPersistedLifetimeCache() = runBlocking {
        val original = handler
        handler = { if (it.url.endsWith("/license-cache")) ApiReply(200, JSONObject().put("token", signed("lifetime")).toString()) else original(it) }
        val first = controller(); ready(first); assertTrue(first.view().automationAllowed)
        handler = { ApiReply(404, """{"error":"license_not_found"}""") }
        failure { first.refreshLicense() }; assertFalse(first.view().automationAllowed)
        val second = controller(); second.initialize(); assertFalse(second.view().automationAllowed)
        assertTrue(second.view().signedIn)
    }
    @Test fun freshUnavailablePlanDoesNotTrapAnotherPlan() = runBlocking {
        val first = controller(); ready(first)
        val original = handler
        handler = { if (it.url.endsWith("/checkout") && JSONObject(it.body).getString("plan") == "lifetime") ApiReply(503, """{"error":"plan_unavailable"}""") else original(it) }
        failure { first.checkout("lifetime") }
        assertEquals("uncertain", first.checkout("monthly").state)
    }
    @Test fun uncertainIntentThenUnavailableStillPreventsChangingPlan() = runBlocking {
        val first = controller(); ready(first); first.checkout("monthly")
        handler = { ApiReply(503, """{"error":"plan_unavailable"}""") }
        failure { first.checkout("monthly") }
        failure { first.checkout("lifetime") }
        assertEquals(2, calls.count { it.url.endsWith("/checkout") })
    }
    @Test fun clearProtectedThenLoginRecoversExistingIdentityWithoutRegisteringAgain() = runBlocking {
        val first = controller(); ready(first)
        val key = JSONObject(calls.single { it.url.endsWith("/register_business") }.body).getString("p_request_key")
        val original = handler
        handler = { when {
            it.url.endsWith("/recover_business") -> ApiReply(200, """{"found":true,"business_id":"$business","device_id":"$device","request_key":"$key","name":"Loja antiga","timezone":"America/Sao_Paulo"}""")
            it.url.endsWith("/activate_trial") -> ApiReply(400, """{"message":"trial already used"}""")
            else -> original(it)
        } }
        first.clearProtectedAccount(); first.signIn("owner@example.test", "password")
        assertTrue(first.view().hasBusiness); assertEquals("Loja antiga", first.view().businessName)
        first.provisionAndActivate("Nome digitado novo", "Invalid/Zone")
        assertEquals(1, calls.count { it.url.endsWith("/register_business") })
        assertTrue(first.view().automationAllowed)
    }
    @Test fun switchingAccountsBackRecoversFirstAccountWithoutDuplicate() = runBlocking {
        val first = controller(); ready(first)
        val key = JSONObject(calls.single { it.url.endsWith("/register_business") }.body).getString("p_request_key")
        val original = handler; var loginUser = otherUser
        handler = { when {
            it.url.contains("grant_type=password") -> auth(loginUser)
            it.url.endsWith("/recover_business") && loginUser == user -> ApiReply(200, """{"found":true,"business_id":"$business","device_id":"$device","request_key":"$key","name":"Loja","timezone":"America/Sao_Paulo"}""")
            else -> original(it)
        } }
        first.signIn("other@example.test", "password"); assertFalse(first.view().hasBusiness)
        loginUser = user; first.signIn("owner@example.test", "password")
        assertTrue(first.view().hasBusiness)
        assertEquals(1, calls.count { it.url.endsWith("/register_business") })
    }
    @Test fun recoveryFailureDoesNotPermitDuplicateProvisioning() = runBlocking {
        val first = controller(); first.initialize()
        val original = handler
        handler = { if (it.url.endsWith("/recover_business")) throw IllegalStateException("offline") else original(it) }
        failure { first.signIn("owner@example.test", "password") }
        failure { first.provisionAndActivate("Loja", "America/Sao_Paulo") }
        assertFalse(first.view().pendingRegistration)
        assertEquals(0, calls.count { it.url.endsWith("/register_business") })
    }
    @Test fun remoteForbiddenClearsLicenseAndUnauthorizedClearsSession() = runBlocking {
        val first = controller(); ready(first)
        handler = { ApiReply(403, "{}") }; failure { first.refreshLicense() }
        assertFalse(first.view().automationAllowed); assertTrue(first.view().signedIn)
        handler = { ApiReply(401, "{}") }; failure { first.refreshLicense() }
        assertFalse(first.view().signedIn)
    }
    @Test fun transferPersistsRequestBeforeUncertainNetworkAndInvalidatesOldCache() = runBlocking {
        val first = controller(); ready(first)
        val original = handler
        handler = { if (it.url.endsWith("/transfer_device")) throw IllegalStateException("lost response") else original(it) }
        failure { first.transferTo(UUID.fromString(business)) }
        assertFalse(first.view().automationAllowed)
        failure { first.refreshLicense() }
        failure { first.provisionAndActivate("Loja", "America/Sao_Paulo") }
        failure { first.checkout("monthly") }
        val request = calls.last { it.url.endsWith("/transfer_device") }
        val key = JSONObject(request.body).getString("p_request_key")
        assertTrue(storage.value!!.contains(key))
        val second = controller(); second.initialize()
        failure { second.transferTo(UUID.randomUUID()) }
        assertEquals(1, calls.count { it.url.endsWith("/transfer_device") })
        handler = { when {
            it.url.endsWith("/transfer_device") -> ApiReply(200, """{"business_id":"$business","device_id":"$device","request_key":"$key","name":"Loja transferida","timezone":"America/Sao_Paulo"}""")
            else -> original(it)
        } }
        assertTrue(second.transferTo(UUID.fromString(business)))
        assertEquals(listOf(key, key), calls.filter { it.url.endsWith("/transfer_device") }.map { JSONObject(it.body).getString("p_request_key") })
        assertEquals("Loja transferida", second.view().businessName)
        assertEquals(1, calls.count { it.url.endsWith("/activate_trial") }) // Only the setup activated trial.
    }
    @Test fun transferBeforeFirstLicensePreservesIdentityWithoutStartingTrial() = runBlocking {
        val first = controller(); first.initialize(); first.signIn("owner@example.test", "password")
        handler = { when {
            it.url.endsWith("/transfer_device") -> ApiReply(200, """{"business_id":"$business","device_id":"$device","request_key":"${JSONObject(it.body).getString("p_request_key")}","name":"Loja","timezone":"America/Sao_Paulo"}""")
            it.url.endsWith("/license-cache") -> ApiReply(404, """{"error":"license_not_found"}""")
            else -> error("Unexpected remote call")
        } }
        assertFalse(first.transferTo(UUID.fromString(business)))
        assertTrue(first.view().hasBusiness)
        val second = controller(); second.initialize()
        assertTrue(second.view().hasBusiness)
        assertFalse(second.view().automationAllowed)
        assertEquals(0, calls.count { it.url.endsWith("/activate_trial") || it.url.endsWith("/register_business") })
    }
    @Test fun recoveredCheckoutReadsExistingResourceWithoutCreatingAnotherIntent() = runBlocking {
        val first = controller(); ready(first)
        val original = handler
        handler = { if (it.url.endsWith("/recover_checkout")) ApiReply(200, """{"found":true,"state":"ready","checkoutUrl":"https://www.mercadopago.com.br/existing"}""") else original(it) }
        assertEquals("https://www.mercadopago.com.br/existing", first.recoverCheckout()?.url)
        assertEquals(0, calls.count { it.url.endsWith("/checkout") })
    }
    @Test fun protectedVersionOneMigratesWithoutDiscardingIdentityOrLicense() = runBlocking {
        val first = controller(); ready(first)
        val legacy = JSONObject(storage.value!!).put("version", 1)
        legacy.remove("transferKey"); legacy.remove("transferBusiness")
        storage.value = legacy.toString()
        calls.clear()
        val second = controller(); second.initialize()
        assertTrue(second.view().automationAllowed)
        assertTrue(second.view().hasBusiness)
        assertTrue(calls.isEmpty())
        second.signOut()
        assertEquals(2, JSONObject(storage.value!!).getInt("version"))
    }
    @Test fun transferredIdentityRejectsOldDeviceTokenAndRequiresDestinationSignature() = runBlocking {
        val first = controller(); ready(first)
        val newDevice = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
        val original = handler
        handler = { if (it.url.endsWith("/transfer_device")) ApiReply(200,
            """{"business_id":"$business","device_id":"$newDevice","request_key":"${JSONObject(it.body).getString("p_request_key")}","name":"Loja","timezone":"America/Sao_Paulo"}""") else original(it) }
        failure { first.transferTo(UUID.fromString(business)) }
        assertFalse(first.view().automationAllowed)
        assertEquals(newDevice, JSONObject(calls.last { it.url.endsWith("/license-cache") }.body).getString("deviceId"))
        val second = controller(); second.initialize()
        handler = { ApiReply(200, JSONObject().put("token", signed(bindDevice = newDevice)).toString()) }
        second.refreshLicense()
        assertTrue(second.view().automationAllowed)
    }
}

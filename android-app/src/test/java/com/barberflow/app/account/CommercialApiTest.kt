package com.barberflow.app.account

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CommercialApiTest {
    private val user = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val business = UUID.fromString("20000000-0000-4000-8000-000000000001")
    private val device = UUID.fromString("30000000-0000-4000-8000-000000000001")
    private val identity = BusinessIdentity(business, device)
    private val session = AuthSession(user, "fixture@example.invalid", "access-fixture", "refresh-fixture", 999999)
    private val requests = mutableListOf<ApiRequest>()
    private var reply = ApiReply(200, """{"access_token":"access-fixture","refresh_token":"refresh-fixture","expires_in":3600,"user":{"id":"$user","email":"fixture@example.invalid"}}""")
    private val api = CommercialApi(CommercialConfig("https://fixture.supabase.co", "sb_publishable_fixture"), CommercialTransport { requests += it; reply }, { 1_000L })

    @Test fun `password login uses public API key and never sends password in URL`() = runBlocking {
        val result = api.login("fixture@example.invalid", "fictional-password")
        assertEquals(user, result.userId)
        assertEquals(3_601_000L, result.expiresAt)
        val request = requests.single()
        assertEquals("https://fixture.supabase.co/auth/v1/token?grant_type=password", request.url)
        assertEquals("sb_publishable_fixture", request.headers["apikey"])
        assertNull(request.headers["Authorization"])
        assertEquals("fictional-password", JSONObject(request.body).getString("password"))
        assertFalse(request.toString().contains("fictional-password"))
        assertFalse(result.toString().contains("access-fixture"))
    }
    @Test fun `signup requiring email confirmation creates no fabricated session`() = runBlocking {
        reply = ApiReply(200, """{"id":"$user","email":"fixture@example.invalid"}""")
        assertNull(api.signup("fixture@example.invalid", "fictional-password"))
        assertTrue(requests.single().url.endsWith("/auth/v1/signup"))
        reply = ApiReply(200, "{}")
        assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.signup("fixture@example.invalid", "fictional-password") })
    }
    @Test fun `refresh and logout follow explicit authenticated contracts`() = runBlocking {
        assertEquals(user, api.refresh("refresh-fixture").userId)
        assertTrue(requests.last().url.endsWith("grant_type=refresh_token"))
        assertEquals(setOf("refresh_token"), JSONObject(requests.last().body).keys().asSequence().toSet())
        reply = ApiReply(204, "")
        api.logout(session)
        assertEquals("Bearer access-fixture", requests.last().headers["Authorization"])
    }
    @Test fun `provisioning keeps stable request key and license ignores unsigned claims`() = runBlocking {
        val key = UUID.randomUUID()
        reply = ApiReply(200, """{"business_id":"$business","device_id":"$device"}""")
        assertEquals(identity, api.register(session, key, "Fixture", "America/Sao_Paulo", "a".repeat(64)))
        assertEquals(key.toString(), JSONObject(requests.last().body).getString("p_request_key"))
        reply = ApiReply(200, """{"token":"signed.fixture.token","claims":{"plan":"lifetime"}}""")
        assertEquals("signed.fixture.token", api.license(session, identity))
        assertEquals(business.toString(), JSONObject(requests.last().body).getString("businessId"))
    }
    @Test fun `checkout permits only provider HTTPS URLs and handles trial without URL`() = runBlocking {
        reply = ApiReply(409, """{"state":"trial_active","trialUntil":"2026-09-23T00:00:00Z"}""")
        assertEquals("trial_active", api.checkout(session, identity, UUID.randomUUID(), "monthly").state)
        for (url in listOf("https://www.mercadopago.com.br/checkout?x=1", "https://mercadopago.com.br/subscriptions/checkout")) {
            reply = ApiReply(200, JSONObject().put("state", "ready").put("checkoutUrl", url).toString())
            assertEquals(url, api.checkout(session, identity, UUID.randomUUID(), "monthly").url)
        }
        for (url in listOf("http://mercadopago.com.br/x", "https://mercadopago.com.br.evil.invalid/x", "https://name@mercadopago.com.br/x", "https://mercadopago.com.br:8443/x", "javascript:alert(1)")) {
            reply = ApiReply(200, JSONObject().put("state", "ready").put("checkoutUrl", url).toString())
            assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.checkout(session, identity, UUID.randomUUID(), "monthly") })
        }
    }
    @Test fun `unconfigured or unsafe origins and secret keys never reach transport`() = runBlocking {
        for (config in listOf(CommercialConfig("", ""), CommercialConfig("http://fixture.supabase.co", "sb_publishable_fixture"),
            CommercialConfig("https://name@fixture.supabase.co", "sb_publishable_fixture"), CommercialConfig("https://fixture.supabase.co/path", "sb_publishable_fixture"),
            CommercialConfig("https://fixture.supabase.co", "sb_secret_fixture"))) {
            val unsafe = CommercialApi(config, CommercialTransport { fail("Transport must not be called"); reply })
            assertEquals(ApiFailure.NOT_CONFIGURED, failure { unsafe.login("fixture@example.invalid", "fictional-password") })
        }
    }
    @Test fun `server payload errors and malformed sessions are redacted`() = runBlocking {
        for ((status, expected) in listOf(401 to ApiFailure.AUTH_REQUIRED, 403 to ApiFailure.FORBIDDEN, 500 to ApiFailure.SERVER)) {
            reply = ApiReply(status, "fictional-password access-fixture")
            assertEquals(expected, failure { api.login("fixture@example.invalid", "fictional-password") })
        }
        reply = ApiReply(200, """{"access_token":"access-fixture","refresh_token":"r","expires_in":-1,"user":{"id":"$user","email":"fixture@example.invalid"}}""")
        assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.login("fixture@example.invalid", "fictional-password") })
        reply = ApiReply(400, """{"message":"trial already used","code":"P0001"}""")
        assertEquals(ApiFailure.TRIAL_USED, failure { api.activateTrial(session, identity) })
    }
    @Test fun `disabled plan and open checkout have actionable redacted failures`() = runBlocking {
        reply = ApiReply(503, """{"error":"plan_unavailable"}""")
        assertEquals(ApiFailure.PLAN_UNAVAILABLE, failure { api.checkout(session, identity, UUID.randomUUID(), "lifetime") })
        reply = ApiReply(400, """{"message":"checkout already open","code":"P0001"}""")
        assertEquals(ApiFailure.CHECKOUT_PENDING, failure { api.activateTrial(session, identity) })
    }
    @Test fun `license unavailable response has dedicated endpoint scoped failure`() = runBlocking {
        reply = ApiReply(404, """{"error":"license_not_found"}""")
        assertEquals("LICENSE_UNAVAILABLE", failure { api.license(session, identity) }.name)
        assertEquals(ApiFailure.INVALID_INPUT, failure { api.checkout(session, identity, UUID.randomUUID(), "monthly") })
    }
    @Test fun `recovery accepts strict found result with validated identity and metadata`() = runBlocking {
        reply = ApiReply(200, """{"found":false}""")
        assertNull(api.recover(session, "a".repeat(64)))
        val key = UUID.randomUUID()
        reply = ApiReply(200, """{"found":true,"business_id":"$business","device_id":"$device","request_key":"$key","name":"Loja","timezone":"America/Sao_Paulo"}""")
        assertEquals(RecoveredBusiness(identity, key, "Loja", "America/Sao_Paulo"), api.recover(session, "a".repeat(64)))
        assertEquals(setOf("p_installation_hash"), JSONObject(requests.last().body).keys().asSequence().toSet())
        for (body in listOf("{}", """{"found":"false"}""", """{"found":true}""", reply.body.replace("America/Sao_Paulo", "bad/zone"))) {
            reply = ApiReply(200, body)
            assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.recover(session, "a".repeat(64)) })
        }
    }
    private suspend fun failure(action: suspend () -> Any?): ApiFailure {
        val caught = runCatching { action() }.exceptionOrNull()
        assertTrue(caught is CommercialException)
        assertFalse(caught.toString().contains("fictional-password"))
        return (caught as CommercialException).failure
    }
    @Test fun `owned business listing accepts validated metadata only`() = runBlocking {
        reply = ApiReply(200, """{"businesses":[{"business_id":"$business","name":"Loja","timezone":"America/Sao_Paulo"}]}""")
        assertEquals(listOf(OwnedBusiness(business, "Loja", "America/Sao_Paulo")), api.ownedBusinesses(session))
        assertEquals("Bearer access-fixture", requests.last().headers["Authorization"])
        reply = ApiReply(200, """{"businesses":[{"business_id":"$business","name":"Loja","timezone":"bad/zone"}]}""")
        assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.ownedBusinesses(session) })
    }
    @Test fun `transfer is scoped to requested business and durable request key`() = runBlocking {
        val key = UUID.randomUUID()
        reply = ApiReply(200, """{"business_id":"$business","device_id":"$device","request_key":"$key","name":"Loja","timezone":"America/Sao_Paulo"}""")
        assertEquals(RecoveredBusiness(identity, key, "Loja", "America/Sao_Paulo"), api.transferDevice(session, business, key, "a".repeat(64)))
        val request = requests.last()
        assertEquals(setOf("p_business", "p_request_key", "p_installation_hash"), JSONObject(request.body).keys().asSequence().toSet())
        assertEquals(key.toString(), JSONObject(request.body).getString("p_request_key"))
        assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.transferDevice(session, UUID.randomUUID(), key, "a".repeat(64)) })
        assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.transferDevice(session, business, UUID.randomUUID(), "a".repeat(64)) })
    }
    @Test fun `recover checkout never creates payment and rejects unsafe link`() = runBlocking {
        reply = ApiReply(200, """{"found":true,"state":"ready","checkoutUrl":"https://www.mercadopago.com.br/checkout/existing"}""")
        assertEquals("https://www.mercadopago.com.br/checkout/existing", api.recoverCheckout(session, identity)?.url)
        assertTrue(requests.last().url.endsWith("/rest/v1/rpc/recover_checkout"))
        reply = ApiReply(200, """{"found":false}""")
        assertNull(api.recoverCheckout(session, identity))
        for (body in listOf("""{"found":"false"}""", """{"found":true,"state":"creating","checkoutUrl":"https://www.mercadopago.com.br/x"}""", """{"found":true,"state":"ready","checkoutUrl":"https://evil.invalid/checkout"}""")) {
            reply = ApiReply(200, body)
            assertEquals(ApiFailure.INVALID_RESPONSE, failure { api.recoverCheckout(session, identity) })
        }
    }
}

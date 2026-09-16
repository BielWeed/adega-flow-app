package com.barberflow.app.account

import java.util.UUID
import java.net.URI
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

data class CommercialConfig(val url: String, val publicKey: String)
data class ApiRequest(val url: String, val headers: Map<String, String>, val body: String) {
    override fun toString() = "ApiRequest(redacted)"
}
data class ApiReply(val status: Int, val body: String) {
    override fun toString() = "ApiReply(status=$status, redacted)"
}
fun interface CommercialTransport { suspend fun execute(request: ApiRequest): ApiReply }
data class AuthSession(val userId: UUID, val email: String, val accessToken: String, val refreshToken: String, val expiresAt: Long) {
    override fun toString() = "AuthSession(redacted)"
}
data class BusinessIdentity(val businessId: UUID, val deviceId: UUID)
data class RecoveredBusiness(val identity: BusinessIdentity, val requestKey: UUID, val name: String, val timezone: String)
data class OwnedBusiness(val businessId: UUID, val name: String, val timezone: String)
data class CheckoutResult(val state: String, val url: String?, val trialUntil: String?)
enum class ApiFailure { NOT_CONFIGURED, INVALID_INPUT, AUTH_REQUIRED, FORBIDDEN, NETWORK, SERVER, INVALID_RESPONSE, TRIAL_USED, CHECKOUT_PENDING, PLAN_UNAVAILABLE, LICENSE_UNAVAILABLE }
class CommercialException(val failure: ApiFailure): Exception(failure.name)

class CommercialApi(private val config: CommercialConfig, private val transport: CommercialTransport, private val now: () -> Long = System::currentTimeMillis) {
    suspend fun ownedBusinesses(session: AuthSession): List<OwnedBusiness> {
        val response = call("/rest/v1/rpc/list_owned_businesses", JSONObject(), session)
        return parsed {
            val rows = response.getJSONArray("businesses")
            require(rows.length() <= 100)
            (0 until rows.length()).map { index -> rows.getJSONObject(index).let {
                val name = it.text("name").also { value -> require(value == value.trim() && value.length <= 160) }
                val zone = it.text("timezone").also { value -> java.time.ZoneId.of(value) }
                OwnedBusiness(it.uuid("business_id"), name, zone)
            } }.also { require(it.map { business -> business.businessId }.distinct().size == it.size) }
        }
    }
    suspend fun transferDevice(session: AuthSession, businessId: UUID, key: UUID, installationHash: String): RecoveredBusiness {
        input(Regex("[a-fA-F0-9]{64}").matches(installationHash))
        val response = call("/rest/v1/rpc/transfer_device", JSONObject().put("p_business", businessId.toString())
            .put("p_request_key", key.toString()).put("p_installation_hash", installationHash), session)
        return parsed {
            require(response.uuid("business_id") == businessId && response.uuid("request_key") == key)
            val name = response.text("name").also { require(it == it.trim() && it.length <= 160) }
            val zone = response.text("timezone").also { java.time.ZoneId.of(it) }
            RecoveredBusiness(BusinessIdentity(businessId, response.uuid("device_id")), key, name, zone)
        }
    }
    suspend fun recoverCheckout(session: AuthSession, identity: BusinessIdentity): CheckoutResult? {
        val response = call("/rest/v1/rpc/recover_checkout", JSONObject().put("p_business", identity.businessId.toString())
            .put("p_device", identity.deviceId.toString()), session)
        return parsed {
            val found = response.get("found"); require(found is Boolean)
            if (!found) null else {
                require(response.text("state") == "ready")
                CheckoutResult("ready", response.text("checkoutUrl").also { require(safeCheckoutUrl(it)) }, null)
            }
        }
    }
    suspend fun signup(email: String, password: String): AuthSession? {
        val result = call("/auth/v1/signup", credentials(email, password))
        return if (result.has("access_token")) session(result) else parsed { result.uuid("id"); null }
    }
    suspend fun login(email: String, password: String): AuthSession = session(call("/auth/v1/token?grant_type=password", credentials(email, password)))
    suspend fun refresh(refreshToken: String): AuthSession {
        input(refreshToken.isNotBlank() && refreshToken.length <= 16_384)
        return session(call("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refreshToken)))
    }
    suspend fun logout(session: AuthSession) { call("/auth/v1/logout", JSONObject(), session) }
    suspend fun recover(session: AuthSession, installationHash: String): RecoveredBusiness? {
        input(Regex("[a-fA-F0-9]{64}").matches(installationHash))
        val response = call("/rest/v1/rpc/recover_business", JSONObject().put("p_installation_hash", installationHash), session)
        return parsed {
            val found = response.get("found")
            require(found is Boolean)
            if (!found) null else {
                val name = response.text("name").also { require(it.trim().length in 1..160 && it == it.trim()) }
                val zone = response.text("timezone").also { java.time.ZoneId.of(it) }
                RecoveredBusiness(BusinessIdentity(response.uuid("business_id"), response.uuid("device_id")), response.uuid("request_key"), name, zone)
            }
        }
    }
    suspend fun register(session: AuthSession, key: UUID, name: String, timezone: String, installationHash: String): BusinessIdentity {
        input(name.trim().length in 1..160 && Regex("[a-fA-F0-9]{64}").matches(installationHash))
        try { java.time.ZoneId.of(timezone) } catch (_: Exception) { throw CommercialException(ApiFailure.INVALID_INPUT) }
        val response = call("/rest/v1/rpc/register_business", JSONObject().put("p_request_key", key.toString())
            .put("p_name", name.trim()).put("p_timezone", timezone).put("p_installation_hash", installationHash), session)
        return parsed { BusinessIdentity(response.uuid("business_id"), response.uuid("device_id")) }
    }
    suspend fun activateTrial(session: AuthSession, identity: BusinessIdentity) {
        call("/rest/v1/rpc/activate_trial", JSONObject().put("p_business", identity.businessId.toString()).put("p_device", identity.deviceId.toString()), session)
    }
    suspend fun license(session: AuthSession, identity: BusinessIdentity): String {
        val result = call("/functions/v1/license-cache", identity.json(), session)
        return parsed { result.text("token").also { require(it.length in 1..16_384) } }
    }
    suspend fun checkout(session: AuthSession, identity: BusinessIdentity, key: UUID, plan: String): CheckoutResult {
        input(plan in setOf("monthly", "lifetime"))
        val result = call("/functions/v1/checkout", identity.json().put("key", key.toString()).put("plan", plan), session, acceptConflict = true)
        return parsed {
            val state = result.text("state")
            require(state in setOf("ready", "trial_active", "creating", "uncertain"))
            val url = if (state == "ready") result.text("checkoutUrl").also { require(safeCheckoutUrl(it)) } else null
            val trial = if (state == "trial_active") result.text("trialUntil").also { java.time.Instant.parse(it) } else null
            CheckoutResult(state, url, trial)
        }
    }

    private fun credentials(email: String, password: String): JSONObject {
        input(email.trim().length in 3..254 && email.contains('@') && email.none { it == '\r' || it == '\n' } && password.length in 1..1024)
        return JSONObject().put("email", email.trim()).put("password", password)
    }
    private fun session(result: JSONObject): AuthSession = parsed {
        val user = result.getJSONObject("user")
        val seconds = result.opt("expires_in")
        require((seconds is Int || seconds is Long) && (seconds as Number).toLong() in 1..604_800)
        AuthSession(user.uuid("id"), user.text("email"), result.text("access_token").also { require(it.length <= 16_384 && '\n' !in it && '\r' !in it) },
            result.text("refresh_token").also { require(it.length <= 16_384) }, Math.addExact(now(), (seconds as Number).toLong() * 1000))
    }
    private suspend fun call(path: String, body: JSONObject, session: AuthSession? = null, acceptConflict: Boolean = false): JSONObject {
        val origin = configuredOrigin(config) ?: throw CommercialException(ApiFailure.NOT_CONFIGURED)
        val headers = mutableMapOf("apikey" to config.publicKey, "Content-Type" to "application/json", "Accept" to "application/json")
        if (session != null) {
            input(session.accessToken.isNotBlank() && session.accessToken.none { it == '\r' || it == '\n' })
            headers["Authorization"] = "Bearer ${session.accessToken}"
        }
        val response = try { transport.execute(ApiRequest(origin + path, headers, body.toString())) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: CommercialException) { throw failure }
        catch (_: Exception) { throw CommercialException(ApiFailure.NETWORK) }
        if (response.status == 401) throw CommercialException(ApiFailure.AUTH_REQUIRED)
        if (response.status == 403) throw CommercialException(ApiFailure.FORBIDDEN)
        if (response.body.length > 262_144) throw CommercialException(ApiFailure.INVALID_RESPONSE)
        if (response.status >= 500) {
            val unavailable = response.status == 503 && path == "/functions/v1/checkout" &&
                runCatching { JSONObject(response.body).optString("error") == "plan_unavailable" }.getOrDefault(false)
            throw CommercialException(if (unavailable) ApiFailure.PLAN_UNAVAILABLE else ApiFailure.SERVER)
        }
        val json = if (response.status == 204 && response.body.isBlank()) JSONObject() else parsed { JSONObject(response.body) }
        if (response.status !in 200..299 && !(acceptConflict && response.status == 409 && json.has("state"))) {
            val failure = when {
                path == "/functions/v1/license-cache" && response.status == 404 && json.optString("error") == "license_not_found" -> ApiFailure.LICENSE_UNAVAILABLE
                path == "/rest/v1/rpc/activate_trial" && json.optString("message") == "trial already used" -> ApiFailure.TRIAL_USED
                path == "/rest/v1/rpc/activate_trial" && json.optString("message") == "checkout already open" -> ApiFailure.CHECKOUT_PENDING
                response.status == 409 -> ApiFailure.CHECKOUT_PENDING
                else -> ApiFailure.INVALID_INPUT
            }
            throw CommercialException(failure)
        }
        return json
    }
    private fun BusinessIdentity.json() = JSONObject().put("businessId", businessId.toString()).put("deviceId", deviceId.toString())
    private fun JSONObject.text(name: String): String = (opt(name) as? String)?.takeIf { it.isNotBlank() } ?: error("Invalid response")
    private fun JSONObject.uuid(name: String): UUID = text(name).let { raw -> UUID.fromString(raw).also { require(it.toString().equals(raw, ignoreCase = true)) } }
    private fun input(valid: Boolean) { if (!valid) throw CommercialException(ApiFailure.INVALID_INPUT) }
    private fun <T> parsed(block: () -> T): T = try { block() } catch (_: Exception) { throw CommercialException(ApiFailure.INVALID_RESPONSE) }

    companion object {
        fun configuredOrigin(config: CommercialConfig): String? = try {
            val uri = URI(config.url)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.port == -1 &&
                uri.rawPath in listOf("", "/") && uri.query == null && uri.fragment == null)
            require(config.publicKey.startsWith("sb_publishable_") && config.publicKey.length in 16..1024 && config.publicKey.none { it.isWhitespace() })
            config.url.trimEnd('/')
        } catch (_: Exception) { null }
        fun safeCheckoutUrl(value: String): Boolean = try {
            val uri = URI(value)
            value.length <= 2048 && uri.scheme == "https" && uri.host in setOf("www.mercadopago.com.br", "mercadopago.com.br") &&
                uri.userInfo == null && uri.port == -1 && uri.fragment == null
        } catch (_: Exception) { false }
    }
}

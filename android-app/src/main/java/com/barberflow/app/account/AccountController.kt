package com.barberflow.app.account

import com.barberflow.app.licensing.LicenseVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONTokener
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class AccountTime(val wallMillis: Long, val elapsedMillis: Long, val bootCount: Int)
data class AccountView(val configured: Boolean, val initialized: Boolean, val storageProblem: Boolean,
    val signedIn: Boolean, val email: String?, val businessName: String, val timezone: String,
    val hasBusiness: Boolean, val plan: String?, val expiresAt: String?, val automationAllowed: Boolean,
    val requiresOnline: Boolean, val pendingRegistration: Boolean, val pendingTransferBusiness: UUID? = null)

class AccountController(private val config: CommercialConfig, private val api: CommercialApi,
    private val storage: AccountStorage, private val verifier: LicenseVerifier,
    private val installationHash: String, private val time: () -> AccountTime) {
    suspend fun ownedBusinesses(): List<OwnedBusiness> = mutex.withLock {
        requireReady()
        val session = currentSession()
        remote { api.ownedBusinesses(session) }
    }
    suspend fun transferTo(businessId: UUID): Boolean = mutex.withLock {
        requireReady()
        val session = currentSession()
        if (record.transferBusiness != null && record.transferBusiness != businessId) invalidInput()
        if (record.transferKey == null) save(record.copy(transferKey = UUID.randomUUID(), transferBusiness = businessId, token = null, anchor = null))
        val transferred = remote { api.transferDevice(session, businessId, record.transferKey!!, installationHash) }
        save(record.copy(identity = transferred.identity, registrationKey = transferred.requestKey, name = transferred.name,
            zone = transferred.timezone, token = null, anchor = null, checkoutKey = null, checkoutPlan = null,
            transferKey = null, transferBusiness = null))
        try { fetchLicense(session); true }
        catch (failure: CommercialException) {
            // Transfer already committed and is persisted locally. An unavailable cache does not undo it.
            if (failure.failure in setOf(ApiFailure.NETWORK, ApiFailure.SERVER, ApiFailure.LICENSE_UNAVAILABLE,
                    ApiFailure.FORBIDDEN, ApiFailure.AUTH_REQUIRED)) false else throw failure
        }
    }
    suspend fun recoverCheckout(): CheckoutResult? = mutex.withLock {
        requireReady(); requireNoPendingTransfer()
        val identity = record.identity ?: invalidInput()
        val session = currentSession()
        remote { api.recoverCheckout(session, identity) }
    }
    private data class Record(val origin: String, val owner: UUID? = null, val session: AuthSession? = null,
        val identity: BusinessIdentity? = null, val name: String = "", val zone: String = "America/Sao_Paulo",
        val token: String? = null, val anchor: AccountTime? = null, val registrationKey: UUID? = null,
        val checkoutKey: UUID? = null, val checkoutPlan: String? = null,
        val transferKey: UUID? = null, val transferBusiness: UUID? = null)
    private val mutex = Mutex()
    private val origin = CommercialApi.configuredOrigin(config)
    @Volatile private var record = Record(origin.orEmpty())
    @Volatile private var initialized = false
    @Volatile private var storageProblem = false

    suspend fun initialize(): Unit = mutex.withLock {
        if (initialized) return@withLock
        try {
            val saved = storage.read()
            if (saved != null) record = decode(saved).also { require(it.origin == origin) }
        } catch (_: Exception) {
            storageProblem = true
        }
        initialized = true
    }

    suspend fun signIn(email: String, password: String): Unit = mutex.withLock {
        requireReady()
        acceptSession(api.login(email, password))
        recoverIdentity(record.session!!)
    }

    suspend fun signUp(email: String, password: String): Boolean = mutex.withLock {
        requireReady()
        val session = api.signup(email, password)
        if (session != null) {
            acceptSession(session)
            recoverIdentity(session)
        }
        session == null
    }

    suspend fun provisionAndActivate(name: String, timezone: String): Unit = mutex.withLock {
        requireReady(); requireNoPendingTransfer()
        val session = currentSession()
        recoverIdentity(session)
        if (record.identity == null) {
            val normalized = name.trim()
            if (normalized.length !in 1..160 || !Regex("[a-fA-F0-9]{64}").matches(installationHash)) invalidInput()
            try { ZoneId.of(timezone) } catch (_: Exception) { invalidInput() }
            if (record.registrationKey != null && (record.name != normalized || record.zone != timezone)) invalidInput()
            if (record.registrationKey == null) save(record.copy(registrationKey = UUID.randomUUID(), name = normalized, zone = timezone))
            val identity = remote { api.register(session, record.registrationKey!!, record.name, record.zone, installationHash) }
            save(record.copy(identity = identity))
        }
        try { remote { api.activateTrial(session, record.identity!!) } }
        catch (failure: CommercialException) { if (failure.failure != ApiFailure.TRIAL_USED) throw failure }
        fetchLicense(session)
    }

    suspend fun refreshLicense(): Unit = mutex.withLock {
        requireReady(); requireNoPendingTransfer()
        val session = currentSession()
        if (record.identity == null) invalidInput()
        fetchLicense(session)
    }

    suspend fun checkout(plan: String): CheckoutResult = mutex.withLock {
        requireReady(); requireNoPendingTransfer()
        if (plan !in setOf("monthly", "lifetime") || record.identity == null) invalidInput()
        if (record.checkoutKey != null && record.checkoutPlan != plan) throw CommercialException(ApiFailure.CHECKOUT_PENDING)
        val session = currentSession()
        val freshKey = record.checkoutKey == null
        if (freshKey) save(record.copy(checkoutKey = UUID.randomUUID(), checkoutPlan = plan))
        val result = try { remote { api.checkout(session, record.identity!!, record.checkoutKey!!, plan) } }
        catch (failure: CommercialException) {
            // This specific server response precedes creation. An older key may
            // already identify an uncertain resource, so it must never be reset.
            if (freshKey && failure.failure == ApiFailure.PLAN_UNAVAILABLE) save(record.copy(checkoutKey = null, checkoutPlan = null))
            throw failure
        }
        // trial_active creates no provider intent, so changing the future plan is safe.
        if (result.state == "trial_active") save(record.copy(checkoutKey = null, checkoutPlan = null))
        result
    }

    suspend fun signOut(): Boolean = mutex.withLock {
        requireReady()
        val old = record.session
        save(record.copy(session = null, token = null, anchor = null))
        if (old == null) return@withLock true
        try { api.logout(old); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: CommercialException) { false }
    }

    suspend fun clearProtectedAccount(): Unit = mutex.withLock {
        try { storage.clear() } catch (_: Exception) { storageProblem = true; throw AccountStorageException() }
        record = Record(origin.orEmpty())
        storageProblem = false
        initialized = true
    }

    fun view(): AccountView {
        val snapshot = record
        val identity = snapshot.identity
        val token = snapshot.token
        val anchor = snapshot.anchor
        var plan: String? = null
        var expiry: String? = null
        var allowed = false
        if (origin != null && initialized && !storageProblem && snapshot.transferKey == null && snapshot.session != null && identity != null && token != null && anchor != null) {
            try {
                val now = time()
                val verified = verifier.verify(token, identity.businessId, identity.deviceId, Instant.ofEpochMilli(anchor.wallMillis))
                plan = verified?.plan
                expiry = verified?.expiresAt?.toString()
                val sameBoot = anchor.bootCount >= 0 && now.bootCount == anchor.bootCount && now.elapsedMillis >= anchor.elapsedMillis
                val rollback = now.wallMillis < anchor.wallMillis - 300_000
                val effective = if (sameBoot) maxOf(now.wallMillis, Math.addExact(anchor.wallMillis, now.elapsedMillis - anchor.elapsedMillis))
                    else maxOf(now.wallMillis, anchor.wallMillis)
                allowed = verified != null && !rollback && (sameBoot || verified.plan == "lifetime") &&
                    verifier.verify(token, identity.businessId, identity.deviceId, Instant.ofEpochMilli(effective)) != null
            } catch (_: Exception) { allowed = false }
        }
        return AccountView(origin != null, initialized, storageProblem, snapshot.session != null, snapshot.session?.email,
            snapshot.name, snapshot.zone, identity != null, plan, expiry, allowed,
            !allowed && snapshot.session != null && identity != null, snapshot.registrationKey != null && identity == null,
            snapshot.transferBusiness)
    }

    private fun requireReady() {
        if (!initialized || storageProblem) throw AccountStorageException()
        if (origin == null) throw CommercialException(ApiFailure.NOT_CONFIGURED)
    }
    private fun requireNoPendingTransfer() { if (record.transferKey != null) invalidInput() }

    private fun acceptSession(session: AuthSession) {
        val next = if (record.owner == session.userId) record else Record(origin.orEmpty())
        save(next.copy(owner = session.userId, session = session))
    }

    private suspend fun recoverIdentity(session: AuthSession) {
        if (record.identity != null) return
        val recovered = remote { api.recover(session, installationHash) } ?: return
        save(record.copy(identity = recovered.identity, registrationKey = recovered.requestKey,
            name = recovered.name, zone = recovered.timezone, token = null, anchor = null))
    }

    private suspend fun currentSession(): AuthSession {
        val old = record.session ?: throw CommercialException(ApiFailure.AUTH_REQUIRED)
        if (old.expiresAt > time().wallMillis + 60_000) return old
        val next = remote { api.refresh(old.refreshToken) }
        if (next.userId != old.userId) {
            save(record.copy(session = null, token = null, anchor = null))
            throw CommercialException(ApiFailure.AUTH_REQUIRED)
        }
        save(record.copy(session = next))
        return next
    }

    private suspend fun fetchLicense(session: AuthSession) {
        val identity = record.identity ?: throw CommercialException(ApiFailure.INVALID_INPUT)
        val token = remote { api.license(session, identity) }
        val anchor = time()
        if (verifier.verify(token, identity.businessId, identity.deviceId, Instant.ofEpochMilli(anchor.wallMillis)) == null) {
            save(record.copy(token = null, anchor = null))
            throw CommercialException(ApiFailure.INVALID_RESPONSE)
        }
        save(record.copy(token = token, anchor = anchor))
    }

    private suspend fun <T> remote(action: suspend () -> T): T = try { action() }
    catch (failure: CommercialException) {
        when (failure.failure) {
            ApiFailure.AUTH_REQUIRED -> save(record.copy(session = null, token = null, anchor = null))
            ApiFailure.FORBIDDEN, ApiFailure.LICENSE_UNAVAILABLE -> save(record.copy(token = null, anchor = null))
            else -> Unit // A transient outage must not discard a valid offline license.
        }
        throw failure
    }

    private fun save(next: Record) {
        try { storage.write(encode(next)) }
        catch (_: Exception) { storageProblem = true; throw AccountStorageException() }
        record = next
    }

    private fun encode(value: Record): String {
        fun nullable(value: Any?) = value ?: JSONObject.NULL
        val session = value.session?.let { JSONObject().put("user", it.userId.toString()).put("email", it.email)
            .put("access", it.accessToken).put("refresh", it.refreshToken).put("expires", it.expiresAt) }
        val identity = value.identity?.let { JSONObject().put("business", it.businessId.toString()).put("device", it.deviceId.toString()) }
        val anchor = value.anchor?.let { JSONObject().put("wall", it.wallMillis).put("elapsed", it.elapsedMillis).put("boot", it.bootCount) }
        return JSONObject().put("version", 2).put("origin", value.origin).put("owner", nullable(value.owner?.toString()))
            .put("session", nullable(session)).put("identity", nullable(identity)).put("name", value.name).put("zone", value.zone)
            .put("token", nullable(value.token)).put("anchor", nullable(anchor)).put("registrationKey", nullable(value.registrationKey?.toString()))
            .put("checkoutKey", nullable(value.checkoutKey?.toString())).put("checkoutPlan", nullable(value.checkoutPlan))
            .put("transferKey", nullable(value.transferKey?.toString())).put("transferBusiness", nullable(value.transferBusiness?.toString())).toString()
    }

    private fun decode(raw: String): Record {
        require(raw.length <= 65_536)
        val parser = JSONTokener(raw)
        val json = parser.nextValue() as? JSONObject ?: error("Invalid record")
        require(parser.nextClean() == '\u0000')
        val version = json.opt("version")
        require(version == 1 || version == 2)
        val fields = setOf("version", "origin", "owner", "session", "identity", "name", "zone", "token", "anchor", "registrationKey", "checkoutKey", "checkoutPlan")
        require(json.keys().asSequence().toSet() == fields + if (version == 2) setOf("transferKey", "transferBusiness") else emptySet())
        fun JSONObject.text(key: String) = (get(key) as? String) ?: error("Invalid record")
        fun JSONObject.uuid(key: String): UUID = text(key).let { UUID.fromString(it).also { uuid -> require(uuid.toString() == it) } }
        fun JSONObject.long(key: String): Long = get(key).let { require(it is Int || it is Long); (it as Number).toLong() }
        fun JSONObject.maybeText(key: String): String? = if (isNull(key)) null else text(key)
        fun JSONObject.maybeUuid(key: String): UUID? = if (isNull(key)) null else uuid(key)
        val owner = json.maybeUuid("owner")
        val session = if (json.isNull("session")) null else json.getJSONObject("session").let {
            AuthSession(it.uuid("user"), it.text("email"), it.text("access"), it.text("refresh"), it.long("expires")).also { saved ->
                require(saved.userId == owner && saved.email.length in 3..254 && saved.email.contains('@') && saved.expiresAt > 0)
                require(saved.accessToken.length in 1..16_384 && saved.accessToken.none { char -> char == '\n' || char == '\r' })
                require(saved.refreshToken.length in 1..16_384)
            }
        }
        val identity = if (json.isNull("identity")) null else json.getJSONObject("identity").let { BusinessIdentity(it.uuid("business"), it.uuid("device")) }
        val anchor = if (json.isNull("anchor")) null else json.getJSONObject("anchor").let {
            val boot = it.long("boot"); require(boot in -1L..Int.MAX_VALUE.toLong())
            AccountTime(it.long("wall"), it.long("elapsed"), boot.toInt()).also { saved -> require(saved.wallMillis >= 0 && saved.elapsedMillis >= 0) }
        }
        val name = json.text("name"); require(name.length <= 160)
        val zone = json.text("zone"); ZoneId.of(zone)
        val token = json.maybeText("token"); require(token == null || token.length in 1..16_384)
        val registration = json.maybeUuid("registrationKey")
        val checkout = json.maybeUuid("checkoutKey")
        val plan = json.maybeText("checkoutPlan"); require(plan == null || plan in setOf("monthly", "lifetime"))
        val transferKey = if (version == 2) json.maybeUuid("transferKey") else null
        val transferBusiness = if (version == 2) json.maybeUuid("transferBusiness") else null
        require((transferKey == null) == (transferBusiness == null))
        require(transferKey == null || owner != null && token == null)
        require((checkout == null) == (plan == null))
        require((token == null) == (anchor == null))
        require(owner != null || (identity == null && registration == null && checkout == null))
        require(identity == null || (registration != null && name.isNotBlank()))
        require(token == null || (identity != null && session != null))
        return Record(json.text("origin"), owner, session, identity, name, zone, token, anchor, registration, checkout, plan, transferKey, transferBusiness)
    }

    private fun invalidInput(): Nothing = throw CommercialException(ApiFailure.INVALID_INPUT)
}

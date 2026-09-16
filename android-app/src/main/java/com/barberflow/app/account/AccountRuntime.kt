package com.barberflow.app.account

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.barberflow.app.BuildConfig
import com.barberflow.app.licensing.LicenseVerifier
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/** Process-local controller; constructing it never contacts an external service. */
object AccountRuntime {
    private var instance: AccountController? = null

    @Synchronized fun get(context: Context): AccountController {
        instance?.let { return it }
        val app = context.applicationContext
        val preferences = app.getSharedPreferences("account_installation", Context.MODE_PRIVATE)
        val installation = preferences.getString("id", null) ?: UUID.randomUUID().toString().also {
            if (!preferences.edit().putString("id", it).commit()) throw AccountStorageException()
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(installation.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val config = CommercialConfig(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_PUBLIC_KEY)
        return AccountController(config, CommercialApi(config, HttpsCommercialTransport()),
            AndroidAccountStorage(app), LicenseVerifier(publicKeys()), hash) {
            AccountTime(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
                Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1))
        }.also { instance = it }
    }

    private fun publicKeys(): Map<String, PublicKey> = try {
        val raw = BuildConfig.LICENSE_KEYS_JSON
        require(raw.length <= 16_384)
        val json = JSONObject(raw)
        require(json.length() in 1..16)
        json.keys().asSequence().associateWith { kid ->
            require(kid.length in 1..128)
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(json.getString(kid))))
        }
    } catch (_: Exception) { emptyMap() }
}

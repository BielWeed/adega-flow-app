package com.barberflow.app.activation

import android.content.Context
import java.io.File
import java.security.KeyStore

/**
 * Atualização de quem tinha a versão com conta/servidor: apaga o que ela deixou no aparelho (o
 * arquivo cifrado `account.v1`, a chave dele no AndroidKeyStore e o identificador da instalação).
 * Tudo "melhor esforço": nada aqui pode impedir o app de abrir, e uma etapa que falha é repetida na
 * próxima abertura (a marca de "feito" só é gravada quando todas as etapas deram certo).
 * Idempotente: apagar o que não existe é sucesso.
 */
internal object LegacyAccountMigration {
    private const val ACCOUNT_FILE = "account.v1"
    private const val ACCOUNT_KEY_ALIAS = "barber_flow_account_v1"
    private const val LEGACY_PREFS = "account_installation"
    private const val STATE_PREFS = "activation_state"
    private const val DONE_KEY = "legacy_account_cleaned"

    fun cleanUp(context: Context, deleteKeyAlias: () -> Unit = ::deleteAndroidKeyStoreAlias) {
        val state = runCatching { context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE) }.getOrNull()
        if (runCatching { state?.getBoolean(DONE_KEY, false) }.getOrNull() == true) return

        var allDone = true
        allDone = attempt { deleteFiles(context) } && allDone
        allDone = attempt { deletePreferences(context) } && allDone
        allDone = attempt(deleteKeyAlias) && allDone
        if (allDone) runCatching { state?.edit()?.putBoolean(DONE_KEY, true)?.commit() }
    }

    private fun attempt(step: () -> Unit): Boolean = try {
        step()
        true
    } catch (_: Exception) {
        false
    }

    private fun deleteFiles(context: Context) {
        val dir = context.noBackupFilesDir
        for (suffix in listOf("", ".bak", ".new")) {
            val file = File(dir, ACCOUNT_FILE + suffix)
            if (file.exists() && !file.delete()) error("não foi possível apagar ${file.name}")
        }
    }

    private fun deletePreferences(context: Context) {
        context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteSharedPreferences(LEGACY_PREFS)
    }

    private fun deleteAndroidKeyStoreAlias() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(ACCOUNT_KEY_ALIAS)) keyStore.deleteEntry(ACCOUNT_KEY_ALIAS)
    }
}

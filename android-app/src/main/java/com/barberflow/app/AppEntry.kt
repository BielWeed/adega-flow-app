package com.barberflow.app

import com.barberflow.app.ui.theme.BarberTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sem login: o app abre direto na área de trabalho. A ativação só liga ou desliga o robô do WhatsApp
 * (Instalação › Ativar o aparelho); agenda, clientes e exportação nunca dependem dela.
 */
@Composable
fun AppEntry(db: AppDatabase) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        try {
            withContext(Dispatchers.IO) {
                // Primeiro uso do processo: lê o código guardado e limpa restos da conta antiga.
                ActivationRuntime.get(context).initialize()
                AppStartup.recover(context)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* a Instalação mostra o estado da ativação; o app continua abrindo */ }
    }
    BarberTheme { OperationalApp(db) }
}

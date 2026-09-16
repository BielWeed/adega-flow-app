package com.barberflow.app.update

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.barberflow.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun UpdatePanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configuration = remember { runCatching { UpdateConfiguration(BuildConfig.UPDATE_MANIFEST_URL, BuildConfig.UPDATE_PUBLIC_KEY) }.getOrNull() }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var update by remember { mutableStateOf<VerifiedUpdate?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Atualizações", style = MaterialTheme.typography.titleLarge)
        Text("Versão instalada: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}).")
        if (configuration == null) Text("Canal de atualização não configurado nesta versão. Use o APK fornecido pelo responsável pelo aplicativo.")
        else {
            Text("A consulta manual acessa o canal de atualização. Nenhum dado de clientes ou conta será enviado.")
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true; update = null; feedback = ""
                    try {
                        update = withContext(Dispatchers.IO) { UpdateClient(configuration).check(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE) }
                        feedback = if (update == null) "O manifesto verificado não oferece versão mais recente." else "Nova versão com manifesto assinado."
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { feedback = "Não foi possível verificar a atualização. Confira a conexão e tente novamente." }
                    finally { busy = false }
                }
            }) { Text("Verificar atualização") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (feedback.isNotBlank()) Text(feedback)
        update?.let { candidate ->
            Text("Disponível: ${candidate.versionName} (${candidate.versionCode})")
            Text("SHA-256 publicado: ${candidate.sha256}")
            Text("O download será aberto no navegador. Este aplicativo não baixa nem verifica os bytes do APK e não instala automaticamente. O Android verifica a assinatura durante a instalação.")
            OutlinedButton(onClick = {
                if (System.currentTimeMillis() >= candidate.expiresAt) { update = null; feedback = "Consulta expirada. Verifique a atualização novamente." }
                else try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(candidate.downloadUrl))) }
                catch (_: android.content.ActivityNotFoundException) { feedback = "Nenhum navegador disponível para abrir o download." }
            }) { Text("Abrir download no navegador") }
        }
    }
}

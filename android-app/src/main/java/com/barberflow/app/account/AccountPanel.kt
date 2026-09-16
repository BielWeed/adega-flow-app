package com.barberflow.app.account

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.barberflow.app.messaging.MessagingSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun AccountPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var controller by remember { mutableStateOf<AccountController?>(null) }
    var view by remember { mutableStateOf<AccountView?>(null) }
    var busy by remember { mutableStateOf(true) }
    var feedback by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var timezone by remember { mutableStateOf("America/Sao_Paulo") }
    var resetDialog by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            val account = withContext(Dispatchers.IO) { AccountRuntime.get(context).also { it.initialize() } }
            controller = account
            view = account.view()
            name = view?.businessName.orEmpty()
            timezone = view?.timezone ?: "America/Sao_Paulo"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = "Não foi possível abrir a conta protegida. Tente abrir esta tela novamente." }
        finally { busy = false }
        while (true) { view = controller?.view(); delay(1000) }
    }
    fun action(block: suspend (AccountController) -> String) {
        val account = controller ?: return
        scope.launch {
            busy = true
            try { feedback = withContext(Dispatchers.IO) { block(account) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: CommercialException) { feedback = accountError(failure.failure) }
            catch (_: AccountStorageException) { feedback = "Falha ao salvar a conta protegida. A licença não será usada até recuperar o armazenamento." }
            catch (_: Exception) { feedback = "Operação não concluída. Confira a conexão e tente novamente." }
            finally { view = account.view(); busy = false }
        }
    }
    Text("Conta e licença", style = MaterialTheme.typography.titleLarge)
    Text("Agenda, clientes e exportação permanecem disponíveis sem login. O teste técnico do Painel é separado da licença comercial.")
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (feedback.isNotBlank()) Text(feedback)
    val state = view
    if (state == null) return
    if (!state.configured) {
        Text("Este APK não tem um servidor configurado. Os recursos locais funcionam; cadastro e pagamentos precisam de uma versão configurada pelo responsável pelo aplicativo.")
        return
    }
    if (state.storageProblem) {
        Text("Não foi possível validar os dados protegidos da conta. A automação comercial está bloqueada.")
        OutlinedButton(enabled = !busy, onClick = { resetDialog = true }) { Text("Remover sessão protegida") }
    } else if (!state.signedIn) {
        OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text("Senha") }, singleLine = true, enabled = !busy,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Button(enabled = !busy && email.isNotBlank() && password.isNotEmpty(), onClick = {
            val secret = password; password = ""
            action { it.signIn(email, secret); "Conta conectada. Consulte ou ative sua licença abaixo." }
        }) { Text("Entrar") }
        OutlinedButton(enabled = !busy && email.isNotBlank() && password.isNotEmpty(), onClick = {
            val secret = password; password = ""
            action { if (it.signUp(email, secret)) "Cadastro recebido. Confirme seu email e depois entre nesta tela." else "Conta criada e conectada." }
        }) { Text("Criar conta") }
    } else {
        Text("Conectado: ${state.email.orEmpty()}")
        Text(if (state.automationAllowed) "Licença verificada: ${state.plan}" else "Licença comercial não está válida neste aparelho.")
        state.expiresAt?.let { Text("Validade: $it") }
        if (state.requiresOnline) Text("Conecte à internet e atualize a licença para continuar.")
        if (!state.hasBusiness || state.pendingRegistration) {
            val fixed = state.pendingRegistration
            OutlinedTextField(if (fixed) state.businessName else name, { name = it }, label = { Text("Nome da barbearia") }, enabled = !busy && !fixed, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(if (fixed) state.timezone else timezone, { timezone = it }, label = { Text("Fuso horário") }, enabled = !busy && !fixed, modifier = Modifier.fillMaxWidth())
        } else Text("Barbearia: ${state.businessName}")
        Button(enabled = !busy, onClick = { action {
            it.provisionAndActivate(if (state.pendingRegistration || state.hasBusiness) state.businessName else name,
                if (state.pendingRegistration || state.hasBusiness) state.timezone else timezone)
            "Licença consultada. O teste grátis começa na primeira ativação aceita pelo servidor."
        } }) { Text(if (state.hasBusiness) "Consultar ativação" else "Ativar 7 dias grátis") }
        OutlinedButton(enabled = !busy && state.hasBusiness, onClick = { action { it.refreshLicense(); "Licença atualizada e assinatura verificada." } }) { Text("Atualizar licença") }
        Text("Checkout abre no navegador. Pagamento e liberação comercial ainda dependem da validação da integração pelo responsável.")
        for ((plan, label) in listOf("monthly" to "Assinatura mensal", "lifetime" to "Licença vitalícia")) {
            OutlinedButton(enabled = !busy && state.hasBusiness, onClick = { action { account ->
                val result = account.checkout(plan)
                if (result.state == "ready" && result.url != null && CommercialApi.safeCheckoutUrl(result.url)) {
                    withContext(Dispatchers.Main) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.url))) }
                    "Checkout aberto. Retorne aqui e atualize a licença após a confirmação."
                } else when (result.state) {
                    "trial_active" -> "Seu teste grátis está ativo. O checkout estará disponível após esse período."
                    else -> "Pedido em processamento. Tente consultar novamente; a mesma solicitação será preservada."
                }
            } }) { Text(label) }
        }
        Spacer(Modifier.height(8.dp))
        TextButton(enabled = !busy, onClick = { action {
            MessagingSettings(context).paused = true
            if (it.signOut()) "Sessão encerrada. Agenda preservada; teste de mensagens pausado."
            else "Sessão removida deste aparelho. Sem confirmação de revogação no servidor; agenda preservada e teste de mensagens pausado."
        } }) { Text("Sair da conta") }
    }
    if (resetDialog) AlertDialog(onDismissRequest = { resetDialog = false }, title = { Text("Remover sessão protegida?") },
        text = { Text("Remove apenas a sessão e a licença em cache. A conta no servidor e a agenda local permanecem. Será necessário entrar novamente.") },
        confirmButton = { TextButton(onClick = { resetDialog = false; action { it.clearProtectedAccount(); "Sessão protegida removida. Entre novamente." } }) { Text("Remover") } },
        dismissButton = { TextButton(onClick = { resetDialog = false }) { Text("Voltar") } })
}

private fun accountError(failure: ApiFailure): String = when (failure) {
    ApiFailure.NOT_CONFIGURED -> "Servidor não configurado nesta versão."
    ApiFailure.INVALID_INPUT -> "Confira os dados informados. Se houver um pedido pendente, mantenha seus dados originais."
    ApiFailure.AUTH_REQUIRED -> "Entre novamente para continuar."
    ApiFailure.FORBIDDEN -> "Acesso recusado. Confira a confirmação do email e a autorização deste aparelho."
    ApiFailure.NETWORK -> "Não foi possível conectar. Confira a internet e tente novamente."
    ApiFailure.SERVER -> "Servidor indisponível. Tente novamente mais tarde."
    ApiFailure.INVALID_RESPONSE -> "A resposta do servidor ou a assinatura da licença não foi validada."
    ApiFailure.TRIAL_USED -> "O teste grátis já foi utilizado. Consulte a licença existente."
    ApiFailure.CHECKOUT_PENDING -> "Existe um pedido de pagamento pendente. Consulte o mesmo plano novamente."
    ApiFailure.PLAN_UNAVAILABLE -> "Este plano ainda não está disponível."
    ApiFailure.LICENSE_UNAVAILABLE -> "A licença não está mais disponível. A autorização em cache foi removida."
}

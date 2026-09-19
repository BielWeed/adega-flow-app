package com.barberflow.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.barberflow.app.account.AccountRuntime
import com.barberflow.app.account.AccountView
import com.barberflow.app.account.AccountPanel
import com.barberflow.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

internal class AccountUiOperation {
    var busy by mutableStateOf(false)
    var feedback by mutableStateOf("")
}
internal val LocalAccountUiOperation = staticCompositionLocalOf<AccountUiOperation?> { null }

@Composable
fun AppEntry(db: AppDatabase) {
    val context = LocalContext.current
    val operation = remember { AccountUiOperation() }
    var account by remember { mutableStateOf<AccountView?>(null) }
    var localAccess by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        failed = false
        try {
            val controller = withContext(Dispatchers.IO) { AccountRuntime.get(context).also { it.initialize() } }
            withContext(Dispatchers.IO) { AppStartup.recover(context) }
            while (true) { if (!operation.busy) account = controller.view(); delay(500) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    CompositionLocalProvider(LocalAccountUiOperation provides operation) {
    MaterialTheme {
        val route = entryRoute(account?.initialized == true || failed, account?.signedIn == true, localAccess)
        if (route == EntryRoute.WORKSPACE) {
            OperationalApp(db)
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(20.dp))
                Text("Barber Flow", style = MaterialTheme.typography.headlineLarge)
                Text("Sua barbearia, organizada.", style = MaterialTheme.typography.titleMedium)
                if (route == EntryRoute.LOADING) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Abrindo sua conta…")
                } else {
                    if (failed) {
                        Text("Não foi possível abrir sua conta. Seus dados locais continuam disponíveis.")
                        OutlinedButton(onClick = { retry++ }) { Text("Tentar novamente") }
                    } else {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { AccountPanel(entryMode = true) }
                        }
                    }
                    if (operation.feedback.isNotBlank()) Text(operation.feedback)
                    TextButton(enabled = !operation.busy, onClick = { localAccess = true }) { Text("Continuar com agenda local") }
                    Text("Agenda e exportação disponíveis sem login. Para automatizar respostas, entre na sua conta.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
}

package com.barberflow.app.screens

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.TabHeader
import java.util.UUID

/** Clientes (antiga aba 4), ainda no formato antigo; o redesenho vem na Task 5. Assinatura congelada. */
@Composable
internal fun ClientesScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val dao = db.dao()
    val clients = data.clients
    ScreenColumn {
        TabHeader(overline = if (clients.size == 1) "1 cadastrado" else "${clients.size} cadastrados", title = "Clientes", onOpenInstalacao = host::openInstalacao)
        var editing by remember { mutableStateOf<String?>(null) }
        var name by remember { mutableStateOf("") }
        var phone by remember { mutableStateOf("") }
        Field("Nome do cliente", name) { name = it }
        Field("Telefone", phone) { phone = it }
        Button(enabled = !host.busy, onClick = { host.execute { require(name.isNotBlank()); dao.saveClient(ClientEntity(editing ?: UUID.randomUUID().toString(), name.trim(), phone.trim())); "Cliente salvo." } }) { Text(if (editing == null) "Adicionar cliente" else "Salvar cliente") }
        if (editing != null) TextButton(onClick = { editing = null; name = ""; phone = "" }) { Text("Novo cliente") }
        clients.forEach { client ->
            Text("${client.name} • ${client.phone}")
            TextButton(onClick = { editing = client.id; name = client.name; phone = client.phone }) { Text("Editar ${client.name}") }
        }
    }
}

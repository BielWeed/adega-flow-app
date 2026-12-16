package com.barberflow.app.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * Como as telas rodam uma ação que grava: devolve o texto de resultado que o app mostra no topo.
 * É o `execute` do OperationalApp (fica ocupado, captura erro, nunca deixa a tela quebrar).
 */
internal typealias Execute = (suspend () -> String) -> Unit

@Composable internal fun Field(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = change, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable internal fun Choice(label: String, items: List<Pair<String, String>>, selected: String, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = items.isNotEmpty()) { Text("$label: ${items.find { it.first == selected }?.second ?: "selecione"}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { item -> DropdownMenuItem(text = { Text(item.second) }, onClick = { change(item.first); open = false }) }
        }
    }
}

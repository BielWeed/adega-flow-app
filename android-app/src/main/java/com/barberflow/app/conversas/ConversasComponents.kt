package com.barberflow.app.conversas

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.barberflow.app.ui.RapidTapGuard

/**
 * Confirmação antes de bloquear uma conversa. É o que sobrou do painel de Conversas, que saiu quando as conversas passaram para a
 * tela Clientes: quem ainda a usa é a folha do pedido ("Bloquear" no detalhe do pedido). A tela Clientes tem a própria confirmação.
 */
@Composable
internal fun BlockConfirmationDialog(
    name: String,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Já nasce marcado: impede que o segundo toque de quem abriu o diálogo confirme o bloqueio sem a dona ler.
    val tapGuard = remember { RapidTapGuard().apply { screenChanged() } }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(blockConfirmationTitle(name)) },
        text = {
            Text(
                BLOCK_CONFIRMATION_MESSAGE,
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = { tapGuard.tap(onConfirm) },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Bloquear")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}

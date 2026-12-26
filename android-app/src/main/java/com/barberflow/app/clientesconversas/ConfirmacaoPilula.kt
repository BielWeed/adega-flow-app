package com.barberflow.app.clientesconversas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.barberflow.app.ui.RapidTapGuard

/** A partir daqui os dois botões vão um embaixo do outro (o desenho empilha quando o texto não cabe lado a lado). */
private const val ESCALA_BOTOES_EMPILHADOS = 1.3f
private val VAO_ENTRE_BOTOES = 12.dp
private val RESPIRO_DA_PILULA = 16.dp

/**
 * A confirmação das folhas da tela Clientes, como no desenho (05, 04h): título, explicação e dois botões em pílula,
 * "Cancelar" com contorno e a ação com fundo cheio. [destrutiva]: vermelho (bloquear, remover); senão a cor do app
 * (desbloquear, separar). Só cores que o tema já tem.
 *
 * É própria da tela Clientes de propósito: não reaproveita as confirmações do painel antigo de Conversas (que na Adega só sai na F3).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConfirmacaoPilula(
    titulo: String,
    mensagem: String,
    confirmar: String,
    destrutiva: Boolean,
    ocupado: Boolean,
    onConfirmar: () -> Unit,
    onCancelar: () -> Unit,
) {
    val cores = MaterialTheme.colorScheme
    val densidade = LocalDensity.current
    val medidor = rememberTextMeasurer()
    val estiloDoBotao = estiloDaPilula()
    // Já nasce marcado: impede que o segundo toque de quem abriu o diálogo confirme sem a dona ler.
    val tapGuard = remember { RapidTapGuard().apply { screenChanged() } }
    // Largura nossa (24 dp de cada lado, como no desenho) em vez da do sistema, que varia de aparelho para aparelho.
    BasicAlertDialog(
        onDismissRequest = { if (!ocupado) onCancelar() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cores.surface,
            tonalElevation = 0.dp,
            modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 560.dp).fillMaxWidth(),
        ) {
            // Rola: com a letra em 2x e um texto longo (apagar dados), a caixa passa da altura da tela e os botões seriam espremidos.
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp)) {
                Text(
                    text = titulo,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                    color = cores.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = mensagem,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                    color = cores.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp, bottom = 24.dp),
                )
                val cancelar: @Composable (Modifier) -> Unit = { modificador ->
                    Pilula(ClientesTextos.CANCELAR, !ocupado, modificador, onCancelar, cores.surface, cores.onSurface, BorderStroke(1.dp, cores.outlineVariant))
                }
                val acao: @Composable (Modifier) -> Unit = { modificador ->
                    Pilula(
                        rotulo = confirmar,
                        habilitado = !ocupado,
                        modificador = modificador,
                        onClick = { tapGuard.tap(onConfirmar) },
                        fundo = if (destrutiva) cores.error else cores.primary,
                        tom = if (destrutiva) cores.onError else cores.onPrimary,
                        borda = null,
                    )
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    // A maior palavra de cada botão tem de caber na metade da largura, senão "Desbloquear" parte no meio.
                    val espacoDoTexto = with(densidade) { ((maxWidth - VAO_ENTRE_BOTOES) / 2 - RESPIRO_DA_PILULA * 2).toPx() }
                    val maiorPalavra = remember(confirmar, estiloDoBotao, densidade) {
                        (ClientesTextos.CANCELAR.split(' ') + confirmar.split(' ')).maxOf { medidor.measure(it, estiloDoBotao).size.width }
                    }
                    if (densidade.fontScale >= ESCALA_BOTOES_EMPILHADOS || maiorPalavra > espacoDoTexto) {
                        Column(verticalArrangement = Arrangement.spacedBy(VAO_ENTRE_BOTOES)) {
                            cancelar(Modifier.fillMaxWidth())
                            acao(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(VAO_ENTRE_BOTOES),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            cancelar(Modifier.weight(1f))
                            acao(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun estiloDaPilula() = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium)

@Composable
private fun Pilula(
    rotulo: String,
    habilitado: Boolean,
    modificador: Modifier,
    onClick: () -> Unit,
    fundo: Color,
    tom: Color,
    borda: BorderStroke?,
) {
    Surface(
        onClick = onClick,
        enabled = habilitado,
        modifier = modificador.heightIn(min = 48.dp),
        shape = RoundedCornerShape(24.dp),
        color = fundo,
        contentColor = tom,
        border = borda,
    ) {
        Box(
            modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = RESPIRO_DA_PILULA, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = rotulo,
                style = estiloDaPilula(),
                color = tom,
                textAlign = TextAlign.Center,
            )
        }
    }
}

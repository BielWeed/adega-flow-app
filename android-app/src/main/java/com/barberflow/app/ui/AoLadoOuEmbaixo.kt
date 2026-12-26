package com.barberflow.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/**
 * [principal] à esquerda e [lateral] à direita, centrados na altura, como uma Row em que o principal tem o peso. Quando o que
 * sobra ao lado obrigaria o principal a partir uma palavra (ou ficar mais estreito que [larguraMinima], em pixels), o
 * [lateral] desce para a linha de baixo. Cada um tem um nó raiz; o [lateral] pode não ter nenhum. [vao] separa os dois quando
 * ficam lado a lado; [recuoEmbaixo] alinha o [lateral] que desceu (negativo tira o respiro interno de um botão de texto).
 */
@Composable
internal fun AoLadoOuEmbaixo(
    principal: @Composable () -> Unit,
    lateral: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    larguraMinima: Int = 0,
    sempreAoLado: Boolean = false,
    vaoEmbaixo: Dp = 0.dp,
    vao: Dp = 0.dp,
    recuoEmbaixo: Dp = 0.dp,
    alinhamento: Alignment.Vertical = Alignment.CenterVertically,
) {
    Layout(contents = listOf(principal, lateral), modifier = modifier) { (principais, laterais), limites ->
        val solto = limites.copy(minWidth = 0, minHeight = 0)
        val meio = principais.first()
        val largura = limites.maxWidth
        val recuo = recuoEmbaixo.roundToPx()
        // O lateral que desce recuado não pode passar da borda direita: a largura dele já desconta o recuo.
        val lado = laterais.firstOrNull()?.measure(solto.copy(maxWidth = (largura - recuo.coerceAtLeast(0)).coerceAtLeast(0)))
        val sobra = (largura - (lado?.let { it.width + vao.roundToPx() } ?: 0)).coerceAtLeast(0)
        if (lado == null || sempreAoLado || maxOf(meio.minIntrinsicWidth(Constraints.Infinity), larguraMinima) <= sobra) {
            val corpo = meio.measure(solto.copy(minWidth = sobra, maxWidth = sobra))
            val altura = maxOf(corpo.height, lado?.height ?: 0)
            layout(largura, altura) {
                corpo.placeRelative(0, alinhamento.align(corpo.height, altura))
                lado?.placeRelative(largura - lado.width, alinhamento.align(lado.height, altura))
            }
        } else {
            val corpo = meio.measure(solto.copy(minWidth = largura, maxWidth = largura))
            val espaco = vaoEmbaixo.roundToPx()
            layout(largura, corpo.height + espaco + lado.height) {
                corpo.placeRelative(0, 0)
                lado.placeRelative(recuo, corpo.height + espaco)
            }
        }
    }
}

/**
 * Reduz o tamanho da fonte de [estilo] só quando alguma palavra de [texto] não cabe inteira em [larguraPx],
 * conferindo a medição real com [medidor] após cada passo para compensar arredondamento de fonte.
 */
internal fun estiloSemPartirPalavra(
    texto: String,
    estilo: TextStyle,
    larguraPx: Int,
    medidor: TextMeasurer,
): TextStyle {
    if (larguraPx <= 0 || larguraPx == Constraints.Infinity || !estilo.fontSize.isSpecified) return estilo
    val palavras = texto.split(' ').filter { it.isNotEmpty() }
    if (palavras.isEmpty()) return estilo
    val limites = Constraints(maxWidth = larguraPx)
    fun cabe(candidato: TextStyle): Boolean =
        palavras.all {
            val medido = medidor.measure(it, candidato, constraints = limites)
            medido.lineCount <= 1 && !medido.didOverflowWidth && medido.size.width <= larguraPx
        }
    if (cabe(estilo)) return estilo
    val maiorPx = palavras.maxOf { medidor.measure(it, estilo, softWrap = false, maxLines = 1).size.width }
    if (maiorPx <= 0) return estilo
    fun escalaEstilo(fator: Float): TextStyle = estilo.copy(
        fontSize = estilo.fontSize * fator,
        lineHeight = if (estilo.lineHeight.isSpecified) estilo.lineHeight * fator else estilo.lineHeight,
    )
    var escala = ((larguraPx.toFloat() / maiorPx.toFloat()) * 0.98f).coerceAtMost(0.98f)
    var candidato = escalaEstilo(escala)
    var passos = 0
    while (passos++ < 12 && escala > 0.35f && !cabe(candidato)) {
        escala *= 0.96f
        candidato = escalaEstilo(escala)
    }
    return candidato
}

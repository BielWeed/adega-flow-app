package com.barberflow.app.adega.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.withFrameNanos

/**
 * Rola uma folha até mostrar inteiro o trecho que [medir] devolve (topo e altura em pixels, contados do começo do conteúdo
 * que rola). Não mexe se ele já está à vista; se não cabe na tela, mostra a partir do começo.
 *
 * Vai a um ponto calculado de propósito: `bringIntoView` repassa à folha o que sobra da rolagem, e a folha pode descer e fechar.
 */
internal suspend fun ScrollState.rolarAteMostrar(medir: () -> Pair<Int, Int>) {
    // Um quadro depois, a medida já é a do texto atual (a mensagem pode ter trocado de tamanho).
    withFrameNanos { }
    val (topo, altura) = medir()
    val fim = topo + altura
    when {
        topo < value || altura > viewportSize -> animateScrollTo(topo)
        fim > value + viewportSize -> animateScrollTo(fim - viewportSize)
    }
}

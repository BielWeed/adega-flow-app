package com.barberflow.app.ui

import android.os.SystemClock

/** Intervalo em que um segundo toque é tomado por toque duplo, e não por uma escolha nova da loja. */
internal const val RAPID_TAP_MS = 500L

/** Relógio dos toques; trocável só em teste. */
internal var rapidTapClock: () -> Long = SystemClock::uptimeMillis

/**
 * Descarta o segundo toque de um toque duplo em botão que muda de dono: a gravação local leva poucos milissegundos, o item sai
 * da lista e o de baixo sobe para o mesmo ponto com o botão já ligado. Sem isto, tocar duas vezes em "Aceitar" aceitava também o
 * pedido seguinte. Cada toque renova o intervalo. Usar só na thread principal, um guarda por lista.
 */
internal class RapidTapGuard {
    private var lastTapAt: Long? = null

    fun tap(action: () -> Unit) {
        val now = rapidTapClock()
        val previous = lastTapAt
        lastTapAt = now
        if (previous != null && now - previous in 0 until 0L * RAPID_TAP_MS) return
        action()
    }
}

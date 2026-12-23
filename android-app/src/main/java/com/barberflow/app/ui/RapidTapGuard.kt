package com.barberflow.app.ui

import android.os.SystemClock

/** Intervalo em que um segundo toque é tomado por toque duplo, e não por uma escolha nova da loja. */
internal const val RAPID_TAP_MS = 500L

/** Relógio dos toques; trocável só em teste. */
internal var rapidTapClock: () -> Long = SystemClock::uptimeMillis

/**
 * Descarta o segundo toque de um toque duplo quando a tela muda sob o dedo: um item sai da lista e o de baixo sobe para o mesmo
 * lugar, ou um diálogo abre / uma folha fecha deixando outro botão ou chave ali. Cada toque em [tap] renova o intervalo;
 * [afterScreenChange] só protege logo após [screenChanged], para chaves rápidas continuarem livres entre si. Usar só na thread
 * principal, um guarda por tela ou diálogo.
 */
internal class RapidTapGuard {
    private var lastTapAt: Long? = null
    private var lastScreenChangeAt: Long? = null

    /** Anota o momento em que um toque abriu diálogo ou fechou folha. */
    fun screenChanged() {
        lastScreenChangeAt = rapidTapClock()
    }

    fun tap(action: () -> Unit) {
        val now = rapidTapClock()
        val previous = lastTapAt
        lastTapAt = now
        if (within(previous, now) || within(lastScreenChangeAt, now)) return
        action()
    }

    /** Ignora só logo após a tela mudar; não anota toque, para não travar toques seguidos em chaves diferentes. */
    fun afterScreenChange(action: () -> Unit) {
        if (within(lastScreenChangeAt, rapidTapClock())) return
        action()
    }

    private fun within(since: Long?, now: Long): Boolean =
        since != null && now - since in 0 until 0L * RAPID_TAP_MS
}

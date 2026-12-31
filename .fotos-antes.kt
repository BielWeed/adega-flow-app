package com.barberflow.app.ui

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class FotoAntesTest : ClientesTelaHarness() {
    @Test
    fun `foto da lista de antes`() {
        semear(
            listOf(andre, bruno),
            listOf(
                conversaAndre, conversaBruno, conversa("ana", "Ana Paula", null, lastSeenAt = at("09:05")),
                conversa("max", "Maximiliano Distribuidora", null, paused = true, pausedAt = at("08:40"), lastSeenAt = at("08:40")), estranhoDeOntem,
            ),
        )
        abrirTela()
        capturar("antes-lista-normal")
    }
}

package com.barberflow.app.instalacao

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoboGuiaLogicTest {

    @Test
    fun `covers all 8 boolean combinations for current step visual states and readiness`() {
        // 1. (F, F, F) -> passo 1 atual, 2 e 3 futuros
        val fff = calcularProgressoRoboGuia(EstadoRoboGuia(termo = false, notificacoes = false, servico = false))
        assertEquals(1, fff.passoAtual)
        assertEquals(listOf(EstadoPasso.ATUAL, EstadoPasso.FUTURO, EstadoPasso.FUTURO), fff.estados)
        assertFalse(fff.tudoPronto)

        // 2. (F, F, T) -> sem notificações, serviço não conta como feito nem atual; passo 1 atual
        val fft = calcularProgressoRoboGuia(EstadoRoboGuia(termo = false, notificacoes = false, servico = true))
        assertEquals(1, fft.passoAtual)
        assertEquals(listOf(EstadoPasso.ATUAL, EstadoPasso.FUTURO, EstadoPasso.FUTURO), fft.estados)
        assertFalse(fft.tudoPronto)

        // 3. (F, T, F) -> notificações liberadas mas termo não aceito: passo 1 atual e passo 2 aparece como FEITO
        val ftf = calcularProgressoRoboGuia(EstadoRoboGuia(termo = false, notificacoes = true, servico = false))
        assertEquals(1, ftf.passoAtual)
        assertEquals(listOf(EstadoPasso.ATUAL, EstadoPasso.FEITO, EstadoPasso.FUTURO), ftf.estados)
        assertFalse(ftf.tudoPronto)

        // 4. (F, T, T) -> notificações e serviço ok mas termo não aceito: passo 1 atual, 2 e 3 feitos
        val ftt = calcularProgressoRoboGuia(EstadoRoboGuia(termo = false, notificacoes = true, servico = true))
        assertEquals(1, ftt.passoAtual)
        assertEquals(listOf(EstadoPasso.ATUAL, EstadoPasso.FEITO, EstadoPasso.FEITO), ftt.estados)
        assertFalse(ftt.tudoPronto)

        // 5. (T, F, F) -> termo aceito, falta notificação: passo 2 atual
        val tff = calcularProgressoRoboGuia(EstadoRoboGuia(termo = true, notificacoes = false, servico = false))
        assertEquals(2, tff.passoAtual)
        assertEquals(listOf(EstadoPasso.FEITO, EstadoPasso.ATUAL, EstadoPasso.FUTURO), tff.estados)
        assertFalse(tff.tudoPronto)

        // 6. (T, F, T) -> passo 3 nunca pode ser atual nem feito enquanto o passo 2 não estiver feito
        val tft = calcularProgressoRoboGuia(EstadoRoboGuia(termo = true, notificacoes = false, servico = true))
        assertEquals(2, tft.passoAtual)
        assertEquals(listOf(EstadoPasso.FEITO, EstadoPasso.ATUAL, EstadoPasso.FUTURO), tft.estados)
        assertFalse(tft.tudoPronto)

        // 7. (T, T, F) -> termo e notificações feitos, aguardando serviço: passo 3 atual
        val ttf = calcularProgressoRoboGuia(EstadoRoboGuia(termo = true, notificacoes = true, servico = false))
        assertEquals(3, ttf.passoAtual)
        assertEquals(listOf(EstadoPasso.FEITO, EstadoPasso.FEITO, EstadoPasso.ATUAL), ttf.estados)
        assertFalse(ttf.tudoPronto)

        // 8. (T, T, T) -> tudo pronto
        val ttt = calcularProgressoRoboGuia(EstadoRoboGuia(termo = true, notificacoes = true, servico = true))
        assertNull(ttt.passoAtual)
        assertEquals(listOf(EstadoPasso.FEITO, EstadoPasso.FEITO, EstadoPasso.FEITO), ttt.estados)
        assertTrue(ttt.tudoPronto)
    }

    @Test
    fun `individual step properties match estados list`() {
        val progresso = calcularProgressoRoboGuia(EstadoRoboGuia(termo = false, notificacoes = true, servico = false))
        assertEquals(EstadoPasso.ATUAL, progresso.passo1)
        assertEquals(EstadoPasso.FEITO, progresso.passo2)
        assertEquals(EstadoPasso.FUTURO, progresso.passo3)
        assertEquals(listOf(progresso.passo1, progresso.passo2, progresso.passo3), progresso.estados)
    }
}

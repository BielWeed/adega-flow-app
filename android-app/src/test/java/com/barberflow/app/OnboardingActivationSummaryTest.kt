package com.barberflow.app

import com.barberflow.app.activation.ActivationProblem
import com.barberflow.app.activation.ActivationView
import org.junit.Assert.assertEquals
import org.junit.Test

/** O passo "5. Ativação" do tutorial: os três estados que o plano fixa, mais carregando/erro. */
class OnboardingActivationSummaryTest {
    private fun view(
        initialized: Boolean = true,
        deviceCode: String? = "ABCD-EFGH",
        activated: Boolean = false,
        problem: ActivationProblem? = null,
    ) = ActivationView(initialized, deviceCode, activated, problem)

    @Test fun `activated device says so`() {
        assertEquals("Ativado neste aparelho", activationSummary(view(activated = true), false))
    }

    @Test fun `not activated asks to open the activation place`() {
        assertEquals("Falta ativar: abra Instalação › Ativar o aparelho", activationSummary(view(), false))
    }

    @Test fun `stored code that does not hold still asks to activate again`() {
        assertEquals("Falta ativar: abra Instalação › Ativar o aparelho", activationSummary(view(problem = ActivationProblem.INVALID_CODE), false))
        assertEquals("Falta ativar: abra Instalação › Ativar o aparelho", activationSummary(view(problem = ActivationProblem.STORAGE), false))
    }

    @Test fun `device without identifier says it cannot read the code`() {
        assertEquals(
            "Não foi possível ler o código deste aparelho",
            activationSummary(view(deviceCode = null, problem = ActivationProblem.NO_DEVICE_ID), false),
        )
    }

    @Test fun `loading and error never claim activation`() {
        assertEquals("Consultando ativação…", activationSummary(null, false))
        assertEquals("Consultando ativação…", activationSummary(view(initialized = false), false))
        assertEquals("Não foi possível consultar a ativação", activationSummary(view(activated = true), true))
    }
}

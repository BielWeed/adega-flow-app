package com.barberflow.app.ui

import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.internal.bytecode.InstrumentationConfiguration
import java.util.concurrent.atomic.AtomicInteger

/**
 * Um sandbox do Robolectric por teste. O Robolectric reaproveita o mesmo sandbox entre testes e o Compose guarda
 * em estático (`AndroidUiDispatcher.Main`, `GlobalSnapshotManager`) o Looper do primeiro teste; nos seguintes a
 * tela nunca recompõe depois de uma mudança de estado. Nome de classe inédito na configuração = chave de
 * sandbox inédita = estáticos novos. Custa alguns segundos por teste: use só onde há interação.
 */
class FreshSandboxRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .addInstrumentedClass("com.barberflow.app.ui.FreshSandbox\$${counter.incrementAndGet()}")
            .build()

    private companion object { val counter = AtomicInteger() }
}

package com.barberflow.app.adega.conversation

class PaginaProvaTest {
    private fun grava(nome: String, bloco: () -> Unit) {
        val antes = System.out
        val saida = java.io.ByteArrayOutputStream()
        System.setOut(java.io.PrintStream(saida, true, "UTF-8"))
        try { bloco() } finally { System.setOut(antes) }
        val pasta = java.io.File("build/reports/pagina").apply { mkdirs() }
        java.io.File(pasta, nome).writeBytes(saida.toByteArray())
    }

    @org.junit.Test
    fun conversas() {
        grava("inteira62.txt") { Class.forName("com.barberflow.app.adega.conversation.InteiraKt").getMethod("main").invoke(null) }
        grava("casos62.txt") { Casos.main(emptyArray()) }
    }
}

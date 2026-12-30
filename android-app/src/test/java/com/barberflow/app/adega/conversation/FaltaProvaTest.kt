package com.barberflow.app.adega.conversation

class FaltaProvaTest {
    @org.junit.Test
    fun mede() {
        val antes = System.out
        val saida = java.io.ByteArrayOutputStream()
        System.setOut(java.io.PrintStream(saida, true, "UTF-8"))
        try { Falta.main(emptyArray()) } finally { System.setOut(antes) }
        val pasta = java.io.File("build/reports/pagina").apply { mkdirs() }
        java.io.File(pasta, "falta.txt").writeBytes(saida.toByteArray())
    }
}

package com.barberflow.app.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.DadosDanificadosTela
import com.barberflow.app.EstadoSaidaDoDano
import com.barberflow.app.conversas.BLOCK_CONFIRMATION_MESSAGE
import com.barberflow.app.conversas.BlockConfirmationDialog
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.DanoNoBanco
import com.barberflow.app.instalacao.CopiaPanel
import com.barberflow.app.screens.CopiaActions
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.GraphicsMode.Mode.NATIVE

@GraphicsMode(NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class BackupDialogsLetraGrandeTest : ClientesHarness() {
    private var db: AppDatabase? = null

    @Before
    fun setUp() {
        EstadoSaidaDoDano.limpar()
        BancoDanificado.resetForTest()
    }

    @After
    fun tearDown() {
        fechaHarness()
        EstadoSaidaDoDano.limpar()
        BancoDanificado.resetForTest()
        db?.close()
        db = null
    }

    private fun openInMemoryDb(): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .build()
            .also {
                it.openHelper.writableDatabase
                db = it
            }
    }

    private fun dialogScrollableNode(): SemanticsNode? {
        val dialogRoot = roots().last()
        return dialogRoot.walk().firstOrNull { node ->
            node.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        }
    }

    private fun assertScrollLimited(node: SemanticsNode?, label: String) {
        assertNotNull("$label precisa ter rolagem vertical em 320dp 2.0x", node)
        val height = node!!.heightDp()
        assertTrue("$label precisa ter altura positiva (veio ${height}dp)", height > 0f)
        assertTrue("$label não pode passar de 320dp (veio ${height}dp)", height <= 320f + 1f)
    }

    private fun assertButtonInsideDialog(label: String) {
        val dialogBounds = roots().last().boundsInRoot
        val button = clickableWithText(label)
        val bounds = button.boundsInRoot
        assertTrue("botão '$label' precisa ter área positiva ($bounds)", bounds.width > 0f && bounds.height > 0f)
        assertTrue(
            "botão '$label' ($bounds) saiu da janela do diálogo ($dialogBounds)",
            bounds.left >= dialogBounds.left - 1f &&
                bounds.top >= dialogBounds.top - 1f &&
                bounds.right <= dialogBounds.right + 1f &&
                bounds.bottom <= dialogBounds.bottom + 1f,
        )
    }

    @Test(timeout = 30_000)
    fun `dados danificados confirmation dialog limits text height and stays usable at 320dp 2_0x`() {
        val database = openInMemoryDb()
        val dano = DanoNoBanco(hora = 1_000L, arquivo = "", guardado = false)
        mostrar(fontScale = 2f) {
            DadosDanificadosTela(db = database, dano = dano)
        }

        clicar("Começar do zero")
        mostra("Começar do zero?")
        assertTrue("diálogo precisa abrir em janela própria", roots().size >= 2)

        assertScrollLimited(dialogScrollableNode(), "texto de confirmação")
        assertButtonInsideDialog("Sim, começar do zero")
        assertButtonInsideDialog("Voltar")
        assertTrue("confirmar precisa estar habilitado", clickableWithText("Sim, começar do zero").isEnabled())
        assertTrue("voltar precisa estar habilitado", clickableWithText("Voltar").isEnabled())
    }

    @Test(timeout = 30_000)
    fun `copia panel erase and restore dialogs limit text height and respect busy at 320dp 2_0x`() {
        val busyState = mutableStateOf(false)
        val restoreUriState = mutableStateOf<Uri?>(null)
        mostrar(fontScale = 2f) {
            Column {
                CopiaPanel(
                    busy = busyState.value,
                    actions = CopiaActions(
                        restoreUri = restoreUriState.value,
                        onExport = {},
                        onPickBackup = {},
                        onRestoreDismiss = { restoreUriState.value = null },
                        onRestoreConfirm = {},
                        onEraseConfirmed = {},
                    ),
                )
            }
        }

        clicar("Apagar dados do aparelho")
        mostra("Apagar dados deste aparelho?")
        assertScrollLimited(dialogScrollableNode(), "diálogo de apagar")
        assertButtonInsideDialog("Apagar dados")
        assertButtonInsideDialog("Cancelar")
        assertTrue(clickableWithText("Apagar dados").isEnabled())
        assertTrue(clickableWithText("Cancelar").isEnabled())

        busyState.value = true
        settle()
        assertFalse(clickableWithText("Apagar dados").isEnabled())
        assertFalse(clickableWithText("Cancelar").isEnabled())

        busyState.value = false
        settle()
        clicar("Cancelar")
        restoreUriState.value = Uri.parse("content://adegaflow/copia.json")
        settle()
        mostra("Restaurar substitui os dados atuais da adega. Continuar?")
        assertScrollLimited(dialogScrollableNode(), "diálogo de restaurar")
        assertButtonInsideDialog("Restaurar")
        assertButtonInsideDialog("Cancelar")
        assertTrue(clickableWithText("Restaurar").isEnabled())
        assertTrue(clickableWithText("Cancelar").isEnabled())
    }

    @Test(timeout = 30_000)
    fun `block confirmation dialog limits text height and disables buttons when busy at 320dp 2_0x`() {
        val busyState = mutableStateOf(false)
        mostrar(fontScale = 2f) {
            BlockConfirmationDialog(
                name = "Cliente com Nome Bem Longo para Testar Quebra",
                busy = busyState.value,
                onConfirm = {},
                onDismiss = {},
            )
        }

        mostra(BLOCK_CONFIRMATION_MESSAGE)
        assertScrollLimited(dialogScrollableNode(), "texto de bloqueio")
        assertButtonInsideDialog("Bloquear")
        assertButtonInsideDialog("Cancelar")
        assertTrue(clickableWithText("Bloquear").isEnabled())
        assertTrue(clickableWithText("Cancelar").isEnabled())

        busyState.value = true
        settle()
        assertFalse(clickableWithText("Bloquear").isEnabled())
        assertFalse(clickableWithText("Cancelar").isEnabled())
    }
}

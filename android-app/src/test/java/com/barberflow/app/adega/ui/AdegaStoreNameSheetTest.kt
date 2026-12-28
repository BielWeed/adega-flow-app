package com.barberflow.app.adega.ui

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class AdegaStoreNameSheetTest : ClientesSheetHarness() {
    @Test
    fun `rejects empty store name without calling onSaveSettings`() {
        var saveCalls = 0
        mostrar {
            AdegaStoreNameSheet(
                settings = StoreSettings(storeName = ""),
                busy = false,
                onSaveSettings = { _, _, _, _ -> saveCalls += 1 },
                onDismiss = {},
            )
        }
        esperar("esperava folha Nome da adega aberta") {
            nodeWithTextOrNull("Salvar") != null
        }

        clicar("Salvar")

        val hasAssertiveError = allUnmergedNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Assertive &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Informe o nome da adega." }
        }
        assertTrue("erro deve usar LiveRegionMode.Assertive", hasAssertiveError)
        assertEquals(0, saveCalls)
    }

    @Test
    fun `rejects whitespace only name then clears error and saves trimmed valid name`() {
        var saveCalls = 0
        var savedName: String? = null
        mostrar {
            AdegaStoreNameSheet(
                settings = StoreSettings(storeName = "Adega Antiga"),
                busy = false,
                onSaveSettings = { _, _, onSuccess, update ->
                    saveCalls += 1
                    savedName = update(StoreSettings(storeName = "Adega Antiga")).storeName
                    onSuccess()
                },
                onDismiss = {},
            )
        }
        esperar("esperava folha Nome da adega aberta") {
            nodeWithTextOrNull("Salvar") != null
        }

        digitar("Nome da adega", "   ")
        clicar("Salvar")

        val hasAssertiveError = allUnmergedNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Assertive &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Informe o nome da adega." }
        }
        assertTrue("erro deve usar LiveRegionMode.Assertive", hasAssertiveError)
        assertEquals(0, saveCalls)
        assertNull(savedName)

        digitar("Nome da adega", "  Adega Nova  ")
        assertNull(nodeWithTextOrNull("Informe o nome da adega."))
        clicar("Salvar")

        assertEquals(1, saveCalls)
        assertEquals("Adega Nova", savedName)
    }
}

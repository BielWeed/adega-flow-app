package com.barberflow.app.adega.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Contador de estoque (`VariantStockCounterSection` via `VariantStockSection`) e diálogo de
 * arquivamento (`ProductEditSheet`) em 320 dp com letra 2x: valores de 5–6 dígitos (`10000`,
 * `99999`, `999999`) não apertam nem cortam horizontalmente e os botões `−`/`+` descem inteiros.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class VariantStockCounterLetraGrandeTest : ClientesSheetHarness() {
    private fun nodeByDesc(desc: String): SemanticsNode =
        roots().last().walk().first {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> d == desc }
        }

    private fun assertFitsHorizontally(node: SemanticsNode, label: String) {
        val results = mutableListOf<TextLayoutResult>()
        val ok = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) == true
        assertTrue("$label: esperava TextLayoutResult", ok && results.isNotEmpty())
        val layout = results.first()
        val needed = layout.multiParagraph.maxIntrinsicWidth
        assertTrue(
            "$label apertado ou cortado na horizontal: width=${layout.size.width}, needed=$needed",
            needed <= layout.size.width + 1f && !layout.didOverflowWidth,
        )
    }

    @Test
    fun `stock counter stacks steppers below full-width field on 320dp at fontScale 2f for 5 and 6 digits`() {
        var count by mutableStateOf("10000")
        mostrar(fontScale = 2f) {
            Box(Modifier.padding(horizontal = 24.dp)) {
                VariantStockSection(
                    index = 0,
                    trackStock = true,
                    stockCountText = count,
                    error = null,
                    enabled = true,
                    onTrackStockChange = {},
                    onCountTextChange = { count = it },
                )
            }
        }
        repeat(3) { settle() }

        val field = nodeByDesc("Quantas ainda tem da embalagem 1")
        val dec = nodeByDesc("Diminuir estoque da embalagem 1")
        val inc = nodeByDesc("Aumentar estoque da embalagem 1")

        assertTrue("campo usa largura cheia (248 dp); veio ${field.widthDp()} dp", field.widthDp() >= 230f)
        assertTrue("− fica abaixo do campo: dec=${dec.boundsInRoot}, field=${field.boundsInRoot}", dec.boundsInRoot.top >= field.boundsInRoot.bottom - 1f)
        assertTrue("+ fica abaixo do campo: inc=${inc.boundsInRoot}, field=${field.boundsInRoot}", inc.boundsInRoot.top >= field.boundsInRoot.bottom - 1f)
        assertTrue("− >= 48 dp", dec.heightDp() >= 48f && dec.widthDp() >= 48f)
        assertTrue("+ >= 48 dp", inc.heightDp() >= 48f && inc.widthDp() >= 48f)
        assertFitsHorizontally(field, "estoque 10000")

        count = "99999"
        repeat(3) { settle() }
        assertFitsHorizontally(nodeByDesc("Quantas ainda tem da embalagem 1"), "estoque 99999")

        count = "999999"
        repeat(3) { settle() }
        assertFitsHorizontally(nodeByDesc("Quantas ainda tem da embalagem 1"), "estoque 999999")

        count = "10000"
        repeat(3) { settle() }
        clicarPorDescricao("Aumentar estoque da embalagem 1")
        assertEquals("10001", count)
        clicarPorDescricao("Diminuir estoque da embalagem 1")
        assertEquals("10000", count)
    }

    private fun clicarPorDescricao(desc: String) {
        val node = nodeByDesc(desc)
        node.config[SemanticsActions.OnClick].action?.invoke()
        repeat(3) { settle() }
    }

    @Test
    fun `archive dialog with long product name keeps confirm and dismiss buttons inside viewport on 320dp at fontScale 2f`() {
        val categoria = Category("cat-beer", "Cervejas", sortOrder = 1)
        val longName = "Cerveja Especial Artesanal Extra Puro Malte Garrafa Retornável Edição 2026"
        val produto = Product("p1", categoria.id, longName, isAlcoholic = true, sortOrder = 1)
        val lata = ProductVariant("v1", produto.id, "Lata", naturalPriceCents = 650L, coldPriceCents = 690L, sortOrder = 0)
        mostrar(fontScale = 2f) {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto,
                existingVariants = listOf(lata),
                initialCategoryId = categoria.id,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = {},
                onArchived = {},
            )
        }
        repeat(3) { settle() }

        // Rola a folha até o rodapé e abre o AlertDialog "Tirar do cardápio?".
        var tentativas = 0
        while (tentativas++ < 25) {
            val rolavel = roots().last().walk().firstOrNull {
                it.config.contains(SemanticsActions.ScrollBy) &&
                    it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            } ?: break
            val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
            val restante = eixo.maxValue() - eixo.value()
            if (restante <= 1f) break
            val moveu = rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, minOf(400f, restante)) == true
            if (!moveu) break
            repeat(3) { settle() }
        }
        clicar("Tirar do cardápio")
        mostra("Tirar do cardápio?", "Confirmar", "Voltar")

        val dialogRoot = roots().last()
        val activityHeight = activity.window.decorView.height.toFloat()
        assertTrue(
            "diálogo não pode passar da altura da tela (${dialogRoot.boundsInRoot.bottom} <= $activityHeight)",
            dialogRoot.boundsInRoot.bottom <= activityHeight + 1f,
        )
        val maxBottom = dialogRoot.boundsInRoot.bottom
        for (label in listOf("Confirmar", "Voltar")) {
            val button = clickableWithText(label)
            assertTrue("$label começa dentro do diálogo", button.boundsInRoot.top >= dialogRoot.boundsInRoot.top - 1f)
            assertTrue("$label cabe no diálogo (${button.boundsInRoot.bottom} <= $maxBottom)", button.boundsInRoot.bottom <= maxBottom + 1f)
        }
    }
}

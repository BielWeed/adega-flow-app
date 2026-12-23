package com.barberflow.app.adega.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Folha de embalagem (`VariantSheet`) em 320 dp com letra 2x: "Pronto" fica em cima e
 * "Remover embalagem" embaixo, ambos de largura cheia, inteiros na raiz, >= 44 dp e acionáveis.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class VariantSheetLetraGrandeTest : ClientesSheetHarness() {
    private val categoria = Category("cat-beer", "Cervejas", sortOrder = 1)
    private val produto = Product("p1", categoria.id, "Heineken 350 ml", isAlcoholic = true, sortOrder = 1)
    private val lata = ProductVariant("v1", produto.id, "Lata", naturalPriceCents = 650L, coldPriceCents = 690L, sortOrder = 0)
    private val fardo = ProductVariant("v2", produto.id, "Fardo com 12", naturalPriceCents = 6990L, coldPriceCents = 7490L, sortOrder = 1)

    private fun abrirFolhaEmbalagem() {
        runBlocking {
            val repo = RoomCatalogRepository(db)
            repo.saveCategory(categoria)
            repo.saveProduct(produto)
            repo.saveVariant(lata)
            repo.saveVariant(fardo)
        }
        mostrar(fontScale = 2f) {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto,
                existingVariants = listOf(lata, fardo),
                initialCategoryId = categoria.id,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = {},
                onArchived = {},
            )
        }
        repeat(3) { settle() }
        clicar("Lata")
        mostra("QUAL EMBALAGEM?")
        repeat(3) { settle() }
    }

    private fun rolarFolhaDoTopoAteOFim() {
        var tentativas = 0
        while (tentativas++ < 20) {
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
    }

    private fun confereBotaoInteiroNaRaiz(no: SemanticsNode, nome: String) {
        val raiz = roots().last().boundsInRoot
        val b = no.boundsInRoot
        assertTrue("$nome precisa ter largura e altura visíveis; bounds=$b", b.width > 0f && b.height > 0f)
        assertTrue(
            "$nome saiu da raiz ($raiz): bounds=$b",
            b.left >= raiz.left - 0.5f &&
                b.right <= raiz.right + 0.5f &&
                b.top >= raiz.top - 0.5f &&
                b.bottom <= raiz.bottom + 0.5f,
        )
        assertTrue(
            "$nome foi cortado: visível=${b.width}x${b.height}, medido=${no.size.width}x${no.size.height}",
            b.width >= no.size.width - 1f && b.height >= no.size.height - 1f,
        )
        assertTrue(
            "$nome precisa de toque >= 44 dp; veio ${no.widthDp()}x${no.heightDp()} dp",
            no.heightDp() >= 44f && no.widthDp() >= 44f,
        )
        assertTrue(
            "$nome precisa de altura visível >= 44 dp; veio ${b.height / density} dp",
            b.height / density >= 44f,
        )
    }

    @Test
    fun `pronto stacks above remover embalagem full width on 320dp at fontScale 2f and applies edit`() {
        abrirFolhaEmbalagem()
        clicar("Garrafa")
        rolarFolhaDoTopoAteOFim()

        val pronto = clickableWithText("Pronto")
        val remover = clickableWithText("Remover embalagem")
        confereBotaoInteiroNaRaiz(pronto, "Pronto")
        confereBotaoInteiroNaRaiz(remover, "Remover embalagem")
        assertTrue(
            "Pronto deve ficar acima de Remover embalagem: pronto=${pronto.boundsInRoot}, remover=${remover.boundsInRoot}",
            remover.boundsInRoot.top >= pronto.boundsInRoot.bottom - 1f,
        )
        assertTrue("Pronto ocupa a largura cheia (272 dp); veio ${pronto.widthDp()} dp", pronto.widthDp() >= 260f)
        assertTrue("Remover embalagem ocupa a largura cheia (272 dp); veio ${remover.widthDp()} dp", remover.widthDp() >= 260f)
        confereInteiro(unmergedTextInside("Pronto", pronto.boundsInRoot), "Pronto 2x")
        confereInteiro(unmergedTextInside("Remover embalagem", remover.boundsInRoot), "Remover embalagem 2x")

        clicar("Pronto")
        esperar("a folha da embalagem fechou") { !texts().contains("QUAL EMBALAGEM?") }
        mostra("Garrafa")
    }

    @Test
    fun `remover embalagem on 320dp at fontScale 2f is whole and removes the row`() {
        abrirFolhaEmbalagem()
        rolarFolhaDoTopoAteOFim()

        val remover = clickableWithText("Remover embalagem")
        confereBotaoInteiroNaRaiz(remover, "Remover embalagem")

        clicar("Remover embalagem")
        esperar("a folha da embalagem fechou") { !texts().contains("QUAL EMBALAGEM?") }
        naoMostra("Lata")
        mostra("Fardo com 12")
    }
}

package com.barberflow.app.adega.ui

import android.os.Looper
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.RAPID_TAP_MS
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * Folha do produto (`ProductEditSheet`) em 320 dp com letra 2x (obriga a rolar):
 * tocar em "Salvar produto" no fim da folha quando falta categoria ou nome mostra a mensagem
 * visível logo acima do botão sem salvar nada, e a mensagem some quando a pessoa corrige o campo.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class ProductEditSheetErroVisivelTest : ClientesSheetHarness() {
    private val categoria = Category("cat-beer", "Cervejas", sortOrder = 1)
    private val produto = Product("p1", categoria.id, "Heineken 350 ml", isAlcoholic = true, sortOrder = 1)
    private val lata = ProductVariant("v1", produto.id, "Lata", naturalPriceCents = 650L, coldPriceCents = 690L, sortOrder = 0)

    private fun rolavelDaFolha(): SemanticsNode =
        roots().last().walk().first {
            it.config.contains(SemanticsActions.ScrollBy) &&
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        }

    private fun rolagemAgora(): String =
        rolavelDaFolha().config[SemanticsProperties.VerticalScrollAxisRange].let { "${it.value()}/${it.maxValue()}" }

    private fun rolarFolhaDoTopoAteOFim() {
        var tentativas = 0
        while (tentativas++ < 25) {
            val rolavel = rolavelDaFolha()
            val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
            val restante = eixo.maxValue() - eixo.value()
            if (restante <= 1f) break
            val moveu = rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, minOf(400f, restante)) == true
            if (!moveu) break
            repeat(3) { settle() }
        }
    }

    private fun rolarFolhaAteOTopo() {
        var tentativas = 0
        while (tentativas++ < 25) {
            val rolavel = rolavelDaFolha()
            val atual = rolavel.config[SemanticsProperties.VerticalScrollAxisRange].value()
            if (atual <= 1f) break
            val moveu = rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, -minOf(400f, atual)) == true
            if (!moveu) break
            repeat(3) { settle() }
        }
    }

    private fun nosNaFolhaComTexto(texto: String): List<SemanticsNode> =
        roots().last().walk().filter { no ->
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto }
        }.toList()

    private fun confereVisivelEInteiroNaFolha(no: SemanticsNode, nome: String) {
        val raiz = roots().last().boundsInRoot
        val areaRolavel = rolavelDaFolha().boundsInRoot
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
            "$nome saiu da área rolável ($areaRolavel): bounds=$b",
            b.top >= areaRolavel.top - 0.5f && b.bottom <= areaRolavel.bottom + 0.5f,
        )
        assertTrue(
            "$nome foi cortado: visível=${b.width}x${b.height}, medido=${no.size.width}x${no.size.height}; bounds=$b, área=$areaRolavel, rolagem=${rolagemAgora()}",
            b.width >= no.size.width - 1f && b.height >= no.size.height - 1f,
        )
    }

    private fun confereForaDaAreaVisivel(no: SemanticsNode, nome: String) {
        val areaRolavel = rolavelDaFolha().boundsInRoot
        val b = no.boundsInRoot
        assertTrue(
            "$nome deveria estar fora da área visível ($areaRolavel), mas veio bounds=$b",
            b.height <= 0.5f || b.bottom <= areaRolavel.top + 0.5f || b.top >= areaRolavel.bottom - 0.5f,
        )
    }

    @Test
    fun `saving at the bottom without any category shows the error visible next to the save button and saves nothing`() {
        var salvos = 0
        mostrar(fontScale = 2f) {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = emptyList(),
                existing = null,
                existingVariants = emptyList(),
                initialCategoryId = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = { salvos++ },
                onArchived = {},
                copyFrom = produto,
                copyFromVariants = listOf(lata),
            )
        }
        repeat(3) { settle() }
        val maximoRolagem = rolavelDaFolha().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
        assertTrue("a folha precisa obrigar a rolar em 320x640 com letra 2x; max=$maximoRolagem", maximoRolagem > 0f)

        rolarFolhaDoTopoAteOFim()
        clicar("Salvar produto")
        repeat(3) { settle() }

        val mensagem = "Crie uma categoria antes de cadastrar produtos."
        val nos = nosNaFolhaComTexto(mensagem)
        assertEquals("o erro deve continuar no topo e também aparecer junto do botão; textos=${texts()}", 2, nos.size)
        confereForaDaAreaVisivel(nos.first(), "erro de categoria no topo")

        val erroDoBotao = nos.last()
        confereVisivelEInteiroNaFolha(erroDoBotao, "erro junto de Salvar produto")
        assertEquals(LiveRegionMode.Assertive, erroDoBotao.config.getOrNull(SemanticsProperties.LiveRegion))

        val salvar = clickableWithText("Salvar produto")
        assertTrue(
            "o erro precisa aparecer logo acima de Salvar produto: erro=${erroDoBotao.boundsInRoot}, salvar=${salvar.boundsInRoot}",
            erroDoBotao.boundsInRoot.bottom <= salvar.boundsInRoot.top + 1f,
        )
        assertEquals("nenhum produto pode ser salvo sem categoria", 0, salvos)
        assertTrue("banco deve continuar sem produtos", runBlocking { RoomCatalogRepository(db).snapshot().products }.isEmpty())
    }

    @Test
    fun `saving at the bottom without chosen category shows error next to button and clears after picking category`() {
        var salvos = 0
        mostrar(fontScale = 2f) {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto.copy(categoryId = "cat-removida"),
                existingVariants = listOf(lata),
                initialCategoryId = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = { salvos++ },
                onArchived = {},
            )
        }
        repeat(3) { settle() }
        rolarFolhaDoTopoAteOFim()
        clicar("Salvar produto")
        repeat(3) { settle() }

        val mensagem = "Escolha uma categoria."
        val nos = nosNaFolhaComTexto(mensagem)
        assertEquals("o erro deve aparecer no topo e junto do botão; textos=${texts()}", 2, nos.size)
        confereForaDaAreaVisivel(nos.first(), "erro de categoria no topo")

        val erroDoBotao = nos.last()
        confereVisivelEInteiroNaFolha(erroDoBotao, "erro de categoria junto do botão")
        val salvar = clickableWithText("Salvar produto")
        assertTrue(
            "o erro precisa ficar acima de Salvar produto: erro=${erroDoBotao.boundsInRoot}, salvar=${salvar.boundsInRoot}",
            erroDoBotao.boundsInRoot.bottom <= salvar.boundsInRoot.top + 1f,
        )
        assertEquals("nada pode ser salvo sem categoria escolhida", 0, salvos)
        assertTrue(runBlocking { RoomCatalogRepository(db).snapshot().products }.isEmpty())

        // Corrigir a categoria limpa o aviso do topo e o resumo junto do botão.
        rolarFolhaAteOTopo()
        clicar("Cervejas")
        repeat(3) { settle() }
        naoMostra(mensagem)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h280dp-xhdpi")
    fun `failing to take the product off the menu shows the error whole and keeps the sheet open`() {
        var arquivados = 0
        // Banco vazio: a categoria do produto não existe e "Tirar do cardápio" não consegue gravar.
        mostrar(fontScale = 2f) {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto,
                existingVariants = listOf(lata),
                initialCategoryId = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = {},
                onArchived = { arquivados++ },
                onCopyProduct = {},
            )
        }
        repeat(3) { settle() }
        rolarFolhaDoTopoAteOFim()
        val rolagemAntes = rolavelDaFolha().config[SemanticsProperties.VerticalScrollAxisRange].value()
        clicar("Tirar do cardápio")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))
        clicar("Confirmar")

        val mensagem = "Não foi possível atualizar o produto."
        esperar("esperava o erro na folha") { nosNaFolhaComTexto(mensagem).isNotEmpty() }
        repeat(6) { settle() }
        val raiz = roots().last().boundsInRoot
        val area = rolavelDaFolha().boundsInRoot
        assertTrue("a folha precisa continuar aberta: área=$area, raiz=$raiz", area.top < raiz.bottom - 1f)
        confereVisivelEInteiroNaFolha(nosNaFolhaComTexto(mensagem).single(), "erro ao tirar do cardápio")
        // O aviso nasce acima do que está à vista: a folha tem de subir até ele.
        val rolagemDepois = rolavelDaFolha().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("a folha tinha de subir até o aviso: antes=$rolagemAntes, depois=$rolagemDepois", rolagemDepois < rolagemAntes)
        assertEquals(0, arquivados)
    }

    @Test
    fun `saving at the bottom without name and category shows both errors, re-announces on repeat, and clears on edit`() {
        var salvos = 0
        mostrar(fontScale = 2f) {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto.copy(categoryId = "cat-removida"),
                existingVariants = listOf(lata),
                initialCategoryId = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = { salvos++ },
                onArchived = {},
            )
        }
        repeat(3) { settle() }
        digitar("Nome do produto", "")
        rolarFolhaDoTopoAteOFim()
        clicar("Salvar produto")
        repeat(3) { settle() }

        val esperado = "Informe o nome do produto.\nEscolha uma categoria."
        val primeiroNo = nosNaFolhaComTexto(esperado).single()
        confereVisivelEInteiroNaFolha(primeiroNo, "resumo com nome e categoria")
        assertEquals(LiveRegionMode.Assertive, primeiroNo.config.getOrNull(SemanticsProperties.LiveRegion))
        val primeiroTexto = primeiroNo.config[SemanticsProperties.Text].single().text

        // Tocar de novo alterna o caractere invisível para o leitor de tela anunciar novamente.
        clicar("Salvar produto")
        repeat(3) { settle() }
        val segundoNo = roots().last().walk().first { no ->
            no.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Assertive &&
                no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.startsWith(esperado) }
        }
        confereVisivelEInteiroNaFolha(segundoNo, "resumo reanunciado")
        val segundoTexto = segundoNo.config[SemanticsProperties.Text].single().text
        assertTrue("o texto precisa alternar para reanunciar: [$primeiroTexto] [$segundoTexto]", primeiroTexto != segundoTexto)
        assertEquals(0, salvos)
        assertTrue(runBlocking { RoomCatalogRepository(db).snapshot().products }.isEmpty())

        // Corrigir o nome faz a mensagem junto do botão sumir.
        rolarFolhaAteOTopo()
        digitar("Nome do produto", "Heineken 350 ml")
        repeat(3) { settle() }
        assertFalse(
            "resumo junto do botão precisa sumir após editar o nome; textos=${texts()}",
            texts().any { it.startsWith(esperado) },
        )
    }
}

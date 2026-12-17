package com.barberflow.app.adega.ui

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.ShellTestActivity
import com.barberflow.app.ui.shell.AppMode
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Testes de tela da aba Cardápio (contagem, em falta num toque, cadastro/edição, validação e busca). */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class CardapioScreenTest : ShellHarness() {

    private fun launchCardapio(): ShellTestActivity {
        ShellTestActivity.mode = AppMode.ADEGA
        return launch(AppMode.ADEGA.initialState.navigate(Destination.Tab(MainTab.CARDAPIO)))
    }

    private fun <T> awaitDb(read: suspend () -> T, ok: (T) -> Boolean): T {
        var value = runBlocking { read() }
        var tries = 0
        while (!ok(value) && tries++ < 40) {
            Thread.sleep(25)
            settle()
            value = runBlocking { read() }
        }
        return value
    }

    private fun ShellTestActivity.findTextFields(label: String): List<SemanticsNode> =
        roots(this).asReversed().flatMap { it.walk().toList() }.filter { node ->
            node.config.contains(SemanticsActions.SetText) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        }

    private fun ShellTestActivity.setText(label: String, value: String, occurrence: Int = 0) {
        val fields = findTextFields(label)
        assertTrue(
            "esperava ao menos ${occurrence + 1} campo(s) '$label'; encontrou ${fields.size}; textos: ${texts(this)}",
            fields.size > occurrence,
        )
        val ok = fields[occurrence].config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        check(ok) { "o campo '$label' (#$occurrence) recusou o texto '$value'" }
        settle()
    }

    private fun ShellTestActivity.setTextByContentDescription(description: String, value: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.SetText) &&
                candidate.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(description)
        } ?: error("nenhum campo com descrição '$description'; textos: ${texts(this)}")
        val ok = node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        check(ok) { "o campo '$description' recusou o texto '$value'" }
        settle()
    }

    private fun ShellTestActivity.toggleSwitchByContentDescription(description: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsProperties.ToggleableState) &&
                candidate.config.contains(SemanticsActions.OnClick) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(description)
                }
        } ?: error("nenhum interruptor com descrição '$description'; textos: ${texts(this)}")
        val ok = node.config[SemanticsActions.OnClick].action!!.invoke()
        check(ok) { "o interruptor '$description' recusou o toque" }
        settle()
    }

    private fun ShellTestActivity.awaitNotShowing(label: String) {
        var tries = 0
        while (texts(this).any { it == label } && tries++ < 40) {
            Thread.sleep(25)
            settle()
        }
    }

    private fun ShellTestActivity.awaitEnabled(label: String) {
        var tries = 0
        while (tries++ < 40) {
            val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
                candidate.config.contains(SemanticsActions.OnClick) &&
                    candidate.walk().any { child ->
                        child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                    }
            }
            if (node != null && !node.config.contains(SemanticsProperties.Disabled)) return
            Thread.sleep(25)
            settle()
        }
    }

    @Test
    fun `shows count and out of stock line`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
            repo.saveProduct(Product("p1", "cat-beer", "Heineken 350 ml", isAlcoholic = true, inStock = true, sortOrder = 1))
            repo.saveVariant(ProductVariant("v1-lata", "p1", "Lata", naturalPriceCents = 650L, coldPriceCents = 650L, sortOrder = 1))
            repo.saveVariant(ProductVariant("v1-fardo", "p1", "Fardo 12", naturalPriceCents = 6990L, coldPriceCents = 6990L, sortOrder = 2))

            repo.saveProduct(Product("p2", "cat-beer", "Brahma Litrão", isAlcoholic = true, inStock = true, sortOrder = 2))
            repo.saveVariant(
                ProductVariant(
                    id = "v2",
                    productId = "p2",
                    label = "1 L",
                    naturalPriceCents = 999L,
                    coldPriceCents = 999L,
                    hasReturnableDeposit = true,
                    depositPriceCents = 800L,
                ),
            )

            repo.saveProduct(Product("p3", "cat-beer", "Skol 350 ml", isAlcoholic = true, inStock = false, sortOrder = 3))
            repo.saveVariant(ProductVariant("v3", "p3", "Lata", naturalPriceCents = 450L, coldPriceCents = 490L))

            // Produto arquivado não entra na contagem nem aparece na lista.
            repo.saveProduct(Product("p4", "cat-beer", "Antarctica Antiga", active = false, inStock = false, sortOrder = 4))
            repo.saveVariant(ProductVariant("v4", "p4", "Lata", naturalPriceCents = 400L, coldPriceCents = null))
        }

        val activity = launchCardapio()
        activity.shows(
            "3 PRODUTOS · 1 EM FALTA",
            "Cardápio",
            "Cervejas",
            "+ Categoria",
            "+ Produto",
            "Heineken 350 ml",
            "Lata R$ 6,50 · Fardo 12 R$ 69,90",
            "Gelada ou natural",
            "Brahma Litrão",
            "R$ 9,99 · sem casco para trocar + R$ 8",
            "Skol 350 ml",
            "EM FALTA — o robô não oferece",
        )
        activity.doesNotShow("Antarctica Antiga")
    }

    @Test
    fun `switch marks product out of stock`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
            repo.saveProduct(Product("p-hnk", "cat-beer", "Heineken 350 ml", isAlcoholic = true, inStock = true))
            repo.saveVariant(ProductVariant("v-lata", "p-hnk", "Lata", naturalPriceCents = 650L, coldPriceCents = 690L))
        }

        val activity = launchCardapio()
        activity.shows("1 PRODUTO · 0 EM FALTA", "Heineken 350 ml")
        activity.doesNotShow("EM FALTA — o robô não oferece")

        activity.toggleSwitchByContentDescription("Estoque de Heineken 350 ml")

        val snap = awaitDb({ repo.snapshot() }, { it.product("p-hnk")?.inStock == false })
        assertFalse(
            "tocar no interruptor deve gravar inStock = false",
            snap.product("p-hnk")!!.inStock,
        )
        activity.shows("1 PRODUTO · 1 EM FALTA", "EM FALTA — o robô não oferece")
    }

    @Test
    fun `new product with two packages is saved`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
        }

        val activity = launchCardapio()
        activity.shows("Cervejas", "+ Produto")
        activity.click("+ Produto")
        activity.shows("Novo produto", "Nome do produto", "Embalagem 1", "Salvar produto")

        activity.setText("Nome do produto", "Heineken 350 ml")
        activity.setText("Embalagem", "Lata", occurrence = 0)
        activity.setText("Preço natural", "6,50", occurrence = 0)
        activity.setText("Preço gelada", "6,90", occurrence = 0)

        activity.click("+ Embalagem")
        activity.shows("Embalagem 2")
        activity.setText("Embalagem", "Fardo 12", occurrence = 1)
        activity.setText("Preço natural", "69,90", occurrence = 1)

        activity.click("Salvar produto")
        activity.shows("Produto salvo.", "Heineken 350 ml")

        val snap = awaitDb({ repo.snapshot() }, { it.products.size == 1 && it.variants.size == 2 })
        assertEquals(1, snap.products.size)
        val savedProduct = snap.products.single()
        assertEquals("Heineken 350 ml", savedProduct.name)
        assertEquals("cat-beer", savedProduct.categoryId)
        assertTrue(savedProduct.temperatureApplies)

        val variants = snap.variants
            .filter { it.productId == savedProduct.id }
            .sortedBy { it.sortOrder }
        assertEquals(2, variants.size)
        assertEquals("Lata", variants[0].label)
        assertEquals(650L, variants[0].naturalPriceCents)
        assertEquals(690L, variants[0].coldPriceCents)
        assertEquals("Fardo 12", variants[1].label)
        assertEquals(6990L, variants[1].naturalPriceCents)
        assertNull(variants[1].coldPriceCents)
    }

    @Test
    fun `invalid price is refused without saving`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
        }

        val activity = launchCardapio()
        activity.shows("Cervejas", "+ Produto")
        activity.click("+ Produto")
        activity.shows("Novo produto", "Salvar produto")

        activity.setText("Nome do produto", "Brahma 350 ml")
        activity.setText("Embalagem", "Lata")
        activity.setText("Preço natural", "abc")
        activity.click("Salvar produto")

        val expectedError = "Preço inválido. Ex.: 6,50"
        activity.shows(expectedError)

        val allRoots = roots(activity)
        assertTrue("folha precisa continuar aberta após erro de preço", allRoots.size >= 2)
        val assertiveError = allRoots.drop(1).flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Assertive &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == expectedError }
                }
        }
        assertNotNull("mensagem de erro de preço deve aparecer dentro da folha com liveRegion Assertive", assertiveError)

        Thread.sleep(100)
        settle()
        val snap = runBlocking { repo.snapshot() }
        assertTrue("nenhum produto pode ser salvo com preço inválido", snap.products.isEmpty())
        assertTrue("nenhuma variação pode ser salva com preço inválido", snap.variants.isEmpty())
    }

    @Test
    fun `zero price and returnable without deposit are refused, thousands saved`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
        }

        val activity = launchCardapio()
        activity.shows("Cervejas", "+ Produto")
        activity.click("+ Produto")
        activity.shows("Novo produto", "Salvar produto")

        activity.setText("Nome do produto", "Brahma Litrão 1 L")
        activity.setText("Embalagem", "1 L")
        activity.setText("Preço natural", "0,00")
        activity.click("Salvar produto")
        activity.shows("O preço precisa ser maior que zero.")

        // Revisão Opus T4: casco ligado sem preço gravava R$ 0 e o robô dava o casco de graça.
        activity.setText("Preço natural", "1.000")
        activity.click("Retornável")
        activity.shows("Preço do casco")
        activity.click("Salvar produto")
        activity.shows("Informe o preço do casco.")
        Thread.sleep(100)
        settle()
        val before = runBlocking { repo.snapshot() }
        assertTrue("nada pode ser salvo com casco sem preço", before.products.isEmpty() && before.variants.isEmpty())

        activity.setText("Preço do casco", "8")
        activity.click("Salvar produto")
        activity.shows("Produto salvo.")

        val snap = awaitDb({ repo.snapshot() }, { it.variants.size == 1 })
        val variant = snap.variants.single()
        assertEquals(100_000L, variant.naturalPriceCents)
        assertTrue(variant.hasReturnableDeposit)
        assertEquals(800L, variant.depositPriceCents)
    }

    @Test
    fun `search finds across categories ignoring accents`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
            repo.saveCategory(Category("cat-soft", "Sem álcool", sortOrder = 2))
            repo.saveProduct(Product("p-beer", "cat-beer", "Heineken 350 ml", isAlcoholic = true))
            repo.saveVariant(ProductVariant("v-beer", "p-beer", "Lata", naturalPriceCents = 650L, coldPriceCents = 690L))
            repo.saveProduct(Product("p-water", "cat-soft", "Água 500 ml", isAlcoholic = false))
            repo.saveVariant(ProductVariant("v-water", "p-water", "Garrafa", naturalPriceCents = 300L, coldPriceCents = 350L))
        }

        val activity = launchCardapio()
        // Primeira categoria selecionada por padrão: mostra Heineken e não mostra Água (de outra categoria).
        activity.shows("Cervejas", "Sem álcool", "Heineken 350 ml")
        activity.doesNotShow("Água 500 ml")

        activity.setTextByContentDescription("Buscar bebida, gelo, combo…", "agua")

        activity.shows("Água 500 ml")
        activity.doesNotShow("Heineken 350 ml")
    }

    @Test
    fun `category creation, temperature off clearing cold price, and archiving work end to end`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-beer", "Cervejas", sortOrder = 1))
            repo.saveProduct(Product("p-gelo", "cat-beer", "Gelo 5 kg", temperatureApplies = true))
            repo.saveVariant(ProductVariant("v-gelo", "p-gelo", "5 kg", naturalPriceCents = 1400L, coldPriceCents = 1600L))
        }

        val activity = launchCardapio()
        activity.shows("Cervejas", "Gelo 5 kg")

        // 1) Criar categoria nova via chip "+ Categoria".
        activity.click("+ Categoria")
        activity.shows("Nova categoria", "Nome da categoria", "Salvar categoria")
        activity.setText("Nome da categoria", "Gelo e carvão")
        activity.setText("Ordem", "2")
        activity.click("Salvar categoria")
        activity.shows("Categoria salva.", "Gelo e carvão")
        activity.awaitNotShowing("Nova categoria")
        val afterCat = awaitDb({ repo.snapshot() }, { snap -> snap.categories.any { it.name == "Gelo e carvão" } })
        val createdCat = afterCat.categories.single { it.name == "Gelo e carvão" }
        assertTrue(createdCat.active)
        assertEquals(2, createdCat.sortOrder)

        // 2) Voltar para Cervejas, editar Gelo 5 kg, desligar "Vende gelada/natural" -> coldPriceCents vira null.
        activity.awaitEnabled("Cervejas")
        activity.click("Cervejas")
        activity.shows("Gelo 5 kg")
        activity.awaitEnabled("Gelo 5 kg")
        activity.click("Gelo 5 kg")
        activity.shows("Editar produto", "Vende gelada/natural", "Preço gelada")

        activity.click("Vende gelada/natural")
        assertEquals(1, activity.findTextFields("Preço").size)
        assertTrue("campo Preço gelada deve sumir quando temperatura está desligada", activity.findTextFields("Preço gelada").isEmpty())
        activity.click("Salvar produto")
        activity.shows("Produto salvo.")
        activity.awaitNotShowing("Editar produto")

        val afterTempOff = awaitDb(
            { repo.snapshot() },
            { snap -> snap.product("p-gelo")?.temperatureApplies == false && snap.variant("v-gelo")?.coldPriceCents == null },
        )
        assertFalse(afterTempOff.product("p-gelo")!!.temperatureApplies)
        assertEquals(1400L, afterTempOff.variant("v-gelo")!!.naturalPriceCents)
        assertNull(afterTempOff.variant("v-gelo")!!.coldPriceCents)

        // 3) Tirar do cardápio -> arquiva (active = false) sem apagar do banco.
        activity.awaitEnabled("Gelo 5 kg")
        activity.click("Gelo 5 kg")
        activity.shows("Editar produto", "Tirar do cardápio")
        activity.awaitEnabled("Tirar do cardápio")
        activity.click("Tirar do cardápio")
        activity.shows("Tirar do cardápio?", "Confirmar")
        activity.awaitEnabled("Confirmar")
        activity.click("Confirmar")

        val afterArchive = awaitDb({ repo.snapshot() }, { it.product("p-gelo")?.active == false })
        assertNotNull("tirar do cardápio não pode apagar o produto do banco", afterArchive.product("p-gelo"))
        assertFalse(afterArchive.product("p-gelo")!!.active)
        activity.shows("0 PRODUTOS · 0 EM FALTA")
        activity.awaitNotShowing("Editar produto")
        activity.doesNotShow("Gelo 5 kg")
    }
}

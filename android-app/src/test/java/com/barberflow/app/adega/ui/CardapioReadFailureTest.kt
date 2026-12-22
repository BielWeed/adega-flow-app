package com.barberflow.app.adega.ui

import com.barberflow.app.TITULO_DADOS_DANIFICADOS
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Prova que erro de leitura em [CardapioScreen] não derruba o app, não mente "cardápio vazio" e recupera no "Tentar de novo". */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class CardapioReadFailureTest : ShellHarness() {

    @Before fun limparBancoDanificadoAntes() {
        BancoDanificado.resetForTest()
    }

    @After fun limparBancoDanificadoDepois() {
        BancoDanificado.resetForTest()
    }

    @Test
    fun `erro de leitura no cardapio nao derruba o app, nao mostra cardapio vazio e recupera no tentar de novo`() {
        val writable = db.openHelper.writableDatabase
        val createVariantsSql = writable
            .query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'product_variants'")
            .use { c -> require(c.moveToFirst()); c.getString(0) }
        writable.execSQL("DROP TABLE product_variants")

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CARDAPIO)))

        assertFalse("falha de leitura no cardápio não pode fechar o app", activity.isFinishing)
        activity.shows("Cardápio", CARDAPIO_READ_FAILED_MESSAGE, "Tentar de novo")
        activity.doesNotShow("Seu cardápio está vazio", "+ Produto", TITULO_DADOS_DANIFICADOS)

        // Quando a tabela volta a responder, "Tentar de novo" recarrega o cardápio real.
        writable.execSQL(createVariantsSql)
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(Category("cat-cervejas", "Cervejas", sortOrder = 1))
            repo.saveProduct(Product("p-hnk", "cat-cervejas", "Heineken 350 ml", isAlcoholic = true, inStock = true))
            repo.saveVariant(ProductVariant("v-lata", "p-hnk", "Lata", naturalPriceCents = 650L, coldPriceCents = 690L))
        }

        activity.click("Tentar de novo")

        assertFalse(activity.isFinishing)
        activity.shows("1 PRODUTO · 0 EM FALTA", "Cervejas", "Heineken 350 ml", "+ Produto")
        activity.doesNotShow(CARDAPIO_READ_FAILED_MESSAGE)
    }
}

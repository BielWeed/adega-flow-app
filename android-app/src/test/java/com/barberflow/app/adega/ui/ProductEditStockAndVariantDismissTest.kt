package com.barberflow.app.adega.ui

import androidx.activity.ComponentDialog
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Cobertura dos achados 1 e 3 da Frente 20:
 * - Item 1: desligar/religar "Estoque acabando" ou editar manualmente a quantidade limpa `stockCountSeen`
 *   para não ignorar recontagem igual ao valor lido após venda em paralelo; já abrir a embalagem e tocar
 *   "Pronto" sem editar o estoque preserva `stockCountSeen`.
 * - Item 3: editar e dispensar `VariantSheet` sem tocar "Pronto" não apaga `variantErrors[id]` da folha pai;
 *   confirmar com "Pronto" revalida e atualiza apenas essa embalagem.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class ProductEditStockAndVariantDismissTest : ClientesSheetHarness() {
    private val categoria = Category("cat-beer", "Cervejas", sortOrder = 1)
    private val produto = Product("p1", categoria.id, "Heineken 350 ml", isAlcoholic = true, sortOrder = 1)
    private val lata = ProductVariant(
        id = "v1",
        productId = produto.id,
        label = "Lata",
        naturalPriceCents = 650L,
        coldPriceCents = 690L,
        sortOrder = 0,
        stockCount = 5,
    )
    private val centro = Neighborhood("b-centro", "Centro", deliveryFeeCents = 500L, sortOrder = 1)
    private val lojaAberta = StoreSettings(
        storeName = "Adega Teste",
        isOpen = true,
        minOrderCents = 1000L,
        pixKey = "adega@exemplo.com",
        pixHolderName = "Adega Teste",
    )

    private fun seedCatalogAndCustomer(clock: Long) = runBlocking {
        val catalogRepo = RoomCatalogRepository(db, now = { clock })
        val storeRepo = RoomStoreRepository(db)
        catalogRepo.saveCategory(categoria)
        assertTrue(catalogRepo.saveProduct(produto))
        assertTrue(catalogRepo.saveVariant(lata))
        storeRepo.saveNeighborhood(centro)
        storeRepo.saveSettings(lojaAberta)
        db.dao().saveClient(
            ClientEntity(
                id = "cli-1",
                name = "Cliente Teste",
                phone = "11900000001",
                nameConfirmed = true,
                age18ConfirmedAt = clock - 60_000L,
                lgpdNoticeShownAt = clock - 60_000L,
                createdAt = clock - 120_000L,
            ),
        )
        db.dao().saveClient(
            ClientEntity(
                id = "cli-2",
                name = "Cliente Teste 2",
                phone = "11900000002",
                nameConfirmed = true,
                age18ConfirmedAt = clock - 60_000L,
                lgpdNoticeShownAt = clock - 60_000L,
                createdAt = clock - 120_000L,
            ),
        )
    }

    private fun sellColdUnits(
        quantity: Int,
        orderKey: String,
        now: Long,
        clientId: String = "cli-1",
        unitPriceCents: Long = 690L,
    ) = runBlocking {
        val orderStore = OrderStore(db)
        val result = orderStore.createOrder(
            OrderDraft(
                orderKey = orderKey,
                clientId = clientId,
                conversationId = null,
                items = listOf(
                    OrderDraftItem(
                        productId = produto.id,
                        variantId = lata.id,
                        temperature = Temperature.COLD,
                        quantity = quantity,
                        expectedUnitPriceCents = unitPriceCents,
                    ),
                ),
                customerBringsDeposit = null,
                neighborhoodId = centro.id,
                deliveryAddress = "Rua A, 10",
                paymentMethod = PaymentMethod.PIX,
                expectedTotalCents = unitPriceCents * quantity + centro.deliveryFeeCents,
            ),
            now = now,
        )
        assertTrue("pedido deveria ser criado, veio $result", result is CreateOrderResult.Created)
    }

    private fun nodeByDescriptionFromTop(descricao: String): SemanticsNode =
        roots().asReversed().flatMap { it.walk().toList() }.firstOrNull { no ->
            no.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == descricao }
        } ?: error("nenhum nó com descrição '$descricao'; descrições=${descriptions()}")

    private fun digitarPorDescricao(descricao: String, valor: String) {
        val no = nodeByDescriptionFromTop(descricao)
        val setText = no.config.getOrNull(SemanticsActions.SetText)?.action
            ?: error("nó '$descricao' não aceita SetText")
        assertTrue("nó '$descricao' recusou '$valor'", setText.invoke(AnnotatedString(valor)))
        settle()
    }

    private fun esperarComSettle(mensagem: String, condicao: () -> Boolean) {
        var tentativas = 0
        while (!condicao() && tentativas++ < 120) {
            Thread.sleep(20)
            settle()
        }
        assertTrue(mensagem, condicao())
    }

    private fun voltarDaFolhaDeCima() {
        (ShadowDialog.getShownDialogs().last { it.isShowing } as ComponentDialog)
            .onBackPressedDispatcher
            .onBackPressed()
        settle()
    }

    private fun rolarFolhaDeCimaAteOFim() {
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
            settle()
        }
    }

    @Test
    fun `stock helpers clear stockCountSeen on toggle and manual count edits`() {
        val original = lata.toDraft()
        assertTrue(original.trackStock)
        assertEquals("5", original.stockCountText)
        assertEquals(5, original.stockCountSeen)

        val turnedOff = applyStockTrackToggle(original, track = false)
        assertFalse(turnedOff.trackStock)
        assertEquals("", turnedOff.stockCountText)
        assertNull(turnedOff.stockCountSeen)

        val turnedOn = applyStockTrackToggle(turnedOff, track = true)
        assertTrue(turnedOn.trackStock)
        assertEquals("", turnedOn.stockCountText)
        assertNull(turnedOn.stockCountSeen)

        val editedSame = applyStockCountChange(original, "5")
        assertEquals("5", editedSame.stockCountText)
        assertNull(editedSame.stockCountSeen)

        val editedDown = applyStockCountChange(original, "4")
        assertEquals("4", editedDown.stockCountText)
        assertNull(editedDown.stockCountSeen)

        val editedBack = applyStockCountChange(editedDown, "5")
        assertEquals("5", editedBack.stockCountText)
        assertNull(editedBack.stockCountSeen)
    }

    @Test
    fun `saving without editing stock preserves parallel sale while toggling or editing 5 to 4 to 5 overwrites`() {
        val tSet = 1_797_500_000_000L
        var clock = tSet
        seedCatalogAndCustomer(clock)
        val repo = RoomCatalogRepository(db, now = { clock })
        val opened = runBlocking { requireNotNull(repo.snapshot().variant(lata.id)) }
        assertEquals(5, opened.stockCount)
        assertEquals(tSet, opened.stockSetAt)

        // Robô vende 2 enquanto a folha está aberta -> banco fica com 3.
        sellColdUnits(quantity = 2, orderKey = "ord-parallel-1", now = tSet + 1_000L)
        assertEquals(3, runBlocking { repo.snapshot().variant(lata.id)?.stockCount })

        // (a) Não editou estoque: apenas trocou preço e tocou Pronto -> stockCountSeen (5) preservado -> mantém 3.
        val priceOnlyDraft = opened.toDraft().copy(coldPrice = "7,50")
        assertEquals(5, priceOnlyDraft.stockCountSeen)
        clock = tSet + 10_000L
        assertTrue(
            runBlocking {
                repo.saveVariant(opened.copy(coldPriceCents = 750L), stockCountSeen = priceOnlyDraft.stockCountSeen)
            },
        )
        val afterPriceOnly = runBlocking { requireNotNull(repo.snapshot().variant(lata.id)) }
        assertEquals(750L, afterPriceOnly.coldPriceCents)
        assertEquals(3, afterPriceOnly.stockCount)
        assertEquals(tSet, afterPriceOnly.stockSetAt)

        // (b) Desligou e religou "Estoque acabando" e digitou 5 -> stockCountSeen virou null -> grava 5 e recarimba.
        val toggledDraft = applyStockCountChange(
            applyStockTrackToggle(applyStockTrackToggle(opened.toDraft(), false), true),
            "5",
        )
        assertNull(toggledDraft.stockCountSeen)
        clock = tSet + 20_000L
        assertTrue(
            runBlocking {
                repo.saveVariant(
                    afterPriceOnly.copy(stockCount = parseStockCountInput(toggledDraft.stockCountText)),
                    stockCountSeen = toggledDraft.stockCountSeen,
                )
            },
        )
        val afterToggle = runBlocking { requireNotNull(repo.snapshot().variant(lata.id)) }
        assertEquals(5, afterToggle.stockCount)
        assertEquals(tSet + 20_000L, afterToggle.stockSetAt)

        // Nova venda em paralelo: 5 -> 3 (cliente novo diferente e preço já atualizado para R$ 7,50).
        sellColdUnits(
            quantity = 2,
            orderKey = "ord-parallel-2",
            now = tSet + 25_000L,
            clientId = "cli-2",
            unitPriceCents = 750L,
        )
        assertEquals(3, runBlocking { repo.snapshot().variant(lata.id)?.stockCount })

        // (c) Editou manualmente 5 -> 4 -> 5 -> stockCountSeen virou null -> grava 5 e recarimba.
        val editedDraft = applyStockCountChange(applyStockCountChange(afterToggle.toDraft(), "4"), "5")
        assertNull(editedDraft.stockCountSeen)
        clock = tSet + 30_000L
        assertTrue(
            runBlocking {
                repo.saveVariant(
                    afterToggle.copy(stockCount = parseStockCountInput(editedDraft.stockCountText)),
                    stockCountSeen = editedDraft.stockCountSeen,
                )
            },
        )
        val afterEdit = runBlocking { requireNotNull(repo.snapshot().variant(lata.id)) }
        assertEquals(5, afterEdit.stockCount)
        assertEquals(tSet + 30_000L, afterEdit.stockSetAt)
    }

    @Test
    fun `ProductEditSheet keeps parallel sale when Pronto tapped without stock edit`() {
        val tSet = 1_797_500_000_000L
        seedCatalogAndCustomer(tSet)
        val existingVariant = runBlocking { requireNotNull(RoomCatalogRepository(db).snapshot().variant(lata.id)) }
        var saved = 0

        mostrar {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto,
                existingVariants = listOf(existingVariant),
                initialCategoryId = categoria.id,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = { saved++ },
                onArchived = {},
            )
        }

        // Venda em paralelo depois que a folha abriu (folha leu 5, banco vai para 3).
        sellColdUnits(quantity = 2, orderKey = "ord-ui-1", now = tSet + 1_000L)
        assertEquals(3, runBlocking { RoomCatalogRepository(db).snapshot().variant(lata.id)?.stockCount })

        // Abre a embalagem, muda apenas o preço gelada e toca "Pronto" (sem tocar no estoque).
        clicar("Lata")
        digitarPorDescricao("Preço gelada da embalagem 1", "7,50")
        clicar("Pronto")
        rolarFolhaDeCimaAteOFim()
        clicar("Salvar produto")

        esperarComSettle("produto deveria ter sido salvo") { saved == 1 }
        val keptAfterPriceSave = runBlocking { requireNotNull(RoomCatalogRepository(db).snapshot().variant(lata.id)) }
        assertEquals(750L, keptAfterPriceSave.coldPriceCents)
        assertEquals(3, keptAfterPriceSave.stockCount)
    }

    @Test
    fun `ProductEditSheet writes 5 after toggling stock off and on and rotating before save`() {
        val tSet = 1_797_500_000_000L
        seedCatalogAndCustomer(tSet)
        val existingVariant = runBlocking { requireNotNull(RoomCatalogRepository(db).snapshot().variant(lata.id)) }
        var saved = 0

        mostrar {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = produto,
                existingVariants = listOf(existingVariant),
                initialCategoryId = categoria.id,
                defaultSortOrder = 1,
                sessionKey = 2,
                onDismiss = {},
                onSaved = { saved++ },
                onArchived = {},
            )
        }

        // Venda em paralelo depois que a folha abriu (folha leu 5, banco vai para 3).
        sellColdUnits(quantity = 2, orderKey = "ord-ui-2", now = tSet + 1_000L)
        assertEquals(3, runBlocking { RoomCatalogRepository(db).snapshot().variant(lata.id)?.stockCount })

        clicar("Lata")
        clicar("Estoque acabando")
        clicar("Estoque acabando")
        digitarPorDescricao("Quantas ainda tem da embalagem 1", "5")
        clicar("Pronto")

        // Gira o celular antes de salvar: stockCountSeen = null precisa sobreviver ao rememberSaveable.
        girar()
        rolarFolhaDeCimaAteOFim()
        clicar("Salvar produto")

        esperarComSettle("produto recontado deveria ter sido salvo") { saved == 1 }
        val overwritten = runBlocking { requireNotNull(RoomCatalogRepository(db).snapshot().variant(lata.id)) }
        assertEquals(5, overwritten.stockCount)
    }

    @Test
    fun `dismissing VariantSheet without Pronto preserves parent variantErrors while Pronto revalidates`() {
        val invalidVariant = lata.copy(naturalPriceCents = 0L, coldPriceCents = null, stockCount = null)
        mostrar {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = listOf(categoria),
                existing = null,
                existingVariants = emptyList(),
                initialCategoryId = categoria.id,
                defaultSortOrder = 1,
                sessionKey = 10,
                onDismiss = {},
                onSaved = {},
                onArchived = {},
                copyFrom = produto,
                copyFromVariants = listOf(invalidVariant),
            )
        }

        // Preço 0 na embalagem copiada -> salvar mostra o erro resumido na tabela da folha pai.
        rolarFolhaDeCimaAteOFim()
        clicar("Salvar produto")
        mostra("Confira o preço", VARIANT_ERRORS_NOTICE)

        // Abre VariantSheet, digita preço válido (limpa erro só dentro da subfolha) e dispensa sem "Pronto".
        val rootsBeforeSubSheet = roots().size
        clicar("Lata")
        esperarComSettle("VariantSheet deveria abrir") { roots().size > rootsBeforeSubSheet }
        digitarPorDescricao("Preço natural da embalagem 1", "10,00")
        voltarDaFolhaDeCima()
        esperarComSettle("VariantSheet deveria fechar ao voltar") { roots().size == rootsBeforeSubSheet }

        // Na folha pai, o preço continua 0 e o erro visível NÃO pode ter sumido.
        assertNotNull("o erro 'Confira o preço' deveria continuar visível após dispensar", nodeWithTextOrNull("Confira o preço"))

        // Abre novamente, digita texto inválido e confirma com "Pronto" -> erro segue presente após revalidação.
        clicar("Lata")
        esperarComSettle("VariantSheet deveria reabrir") { roots().size > rootsBeforeSubSheet }
        digitarPorDescricao("Preço natural da embalagem 1", "abc")
        clicar("Pronto")
        esperarComSettle("VariantSheet deveria fechar ao tocar Pronto") { roots().size == rootsBeforeSubSheet }
        mostra("Confira o preço")

        // Abre novamente, digita preço válido e confirma com "Pronto" -> erro da embalagem some na folha pai.
        clicar("Lata")
        esperarComSettle("VariantSheet deveria reabrir") { roots().size > rootsBeforeSubSheet }
        digitarPorDescricao("Preço natural da embalagem 1", "10,00")
        clicar("Pronto")
        esperarComSettle("VariantSheet deveria fechar ao tocar Pronto") { roots().size == rootsBeforeSubSheet }
        naoMostra("Confira o preço")
    }
}

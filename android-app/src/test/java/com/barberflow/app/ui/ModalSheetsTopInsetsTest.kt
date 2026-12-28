package com.barberflow.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.ui.AdegaStoreNameSheet
import com.barberflow.app.adega.ui.CategoryEditSheet
import com.barberflow.app.adega.ui.ORDER_LOAD_FAILED_MESSAGE
import com.barberflow.app.adega.ui.OrderDetailSheet
import com.barberflow.app.adega.ui.ProductEditSheet
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.clientesconversas.ClienteEditarSheet
import com.barberflow.app.clientesconversas.PodeRemover
import com.barberflow.app.testOrderEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Regressão de edge-to-edge (SDK 35/36, material3 1.3.1) nas `ModalBottomSheet`s dentro da faixa:
 * - Folhas altas não podem deixar o `Surface`, o `DragHandle` nem o cabeçalho invadirem `statusBars` ou `displayCutout`.
 * - Folhas baixas em retrato não ganham vão extra acima do `DragHandle` nem mudam de posição vertical.
 */
@OptIn(ExperimentalMaterial3Api::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w640dp-h360dp-land-xhdpi")
class ModalSheetsTopInsetsTest : ClientesSheetHarness() {
    private fun janelaDeCima(): SemanticsNode = roots().last()

    private fun folhaSurface(): SemanticsNode =
        janelaDeCima().walk().firstOrNull { it.config.contains(SemanticsProperties.PaneTitle) }
            ?: error("nenhum Surface de ModalBottomSheet com PaneTitle na janela de cima")

    private fun dragHandle(): SemanticsNode =
        janelaDeCima().walk().firstOrNull { it.config.contains(SemanticsActions.Dismiss) }
            ?: error("nenhum DragHandle de ModalBottomSheet na janela de cima")

    private fun tituloNaFolha(texto: String): SemanticsNode =
        janelaDeCima().walk().firstOrNull { no ->
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto }
        } ?: error("nenhum texto '$texto' na janela da folha; textos: ${texts()}")

    private fun temTextoNaJanelaDeCima(texto: String): Boolean =
        janelaDeCima().walk().any { no ->
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto }
        }

    private fun aplicarInsetsTopo(statusDp: Int, cutoutDp: Int) {
        val janela = ShadowDialog.getShownDialogs().last { it.isShowing }.window!!.decorView
        val statusPx = (statusDp * density).toInt()
        val cutoutPx = (cutoutDp * density).toInt()
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusPx, 0, 0))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, cutoutPx, 0, 0))
            .build()
        janela.dispatchApplyWindowInsets(insets.toWindowInsets()!!)
        settle()
    }

    private fun diagnosticarJanela(etapa: String, titulo: String): String {
        val dialogs = ShadowDialog.getShownDialogs().joinToString("; ") { d ->
            val v = d.window?.decorView
            "${d.javaClass.simpleName}@${System.identityHashCode(d)}(showing=${d.isShowing},decor=${v?.width}x${v?.height},att=${v?.isAttachedToWindow})"
        }
        val root = janelaDeCima()
        val surf = root.walk().firstOrNull { it.config.contains(SemanticsProperties.PaneTitle) }
        val hnd = root.walk().firstOrNull { it.config.contains(SemanticsActions.Dismiss) }
        val tit = root.walk().firstOrNull { no ->
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == titulo }
        }
        val scr = root.walk().firstOrNull { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        val sr = scr?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        return "[$etapa] dialogs=[$dialogs] " +
            "surf=(root=${surf?.boundsInRoot},win=${surf?.boundsInWindow},placed=${surf?.layoutInfo?.isPlaced},att=${surf?.layoutInfo?.isAttached}) " +
            "hnd=(root=${hnd?.boundsInRoot}) " +
            "tit('$titulo')=(root=${tit?.boundsInRoot},win=${tit?.boundsInWindow},placed=${tit?.layoutInfo?.isPlaced},att=${tit?.layoutInfo?.isAttached}) " +
            "scroll=(val=${sr?.value?.invoke()},max=${sr?.maxValue?.invoke()},root=${scr?.boundsInRoot})"
    }

    private fun conferirTopoRespeitado(rotulo: String, titulo: String, topoEsperadoDp: Int, diagAntes: String = "") {
        val topoEsperadoPx = topoEsperadoDp * density
        val surfaceTop = folhaSurface().boundsInRoot.top
        val handleTop = dragHandle().boundsInRoot.top
        val tituloTop = tituloNaFolha(titulo).boundsInRoot.top
        val diag = { "$diagAntes | ${diagnosticarJanela("$rotulo-depois", titulo)}" }
        assertTrue(
            "[$rotulo] Surface da folha invadiu o topo: top=$surfaceTop < $topoEsperadoPx | ${diag()}",
            surfaceTop >= topoEsperadoPx - 0.5f,
        )
        assertTrue(
            "[$rotulo] DragHandle invadiu o topo: top=$handleTop < $topoEsperadoPx | ${diag()}",
            handleTop >= topoEsperadoPx - 0.5f,
        )
        assertEquals(
            "[$rotulo] DragHandle não pode ganhar vão extra dentro do Surface | ${diag()}",
            surfaceTop,
            handleTop,
            1f,
        )
        assertTrue(
            "[$rotulo] cabeçalho '$titulo' invadiu o topo: top=$tituloTop < $topoEsperadoPx | ${diag()}",
            tituloTop >= topoEsperadoPx - 0.5f,
        )
    }

    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
    @Test
    fun `folha baixa em retrato com topoLivreDaFolha nao ganha vao extra nem desloca com statusBars e displayCutout`() {
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Baixa")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        val surfaceAntes = folhaSurface().boundsInRoot.top
        val handleAntes = dragHandle().boundsInRoot.top
        val tituloAntes = tituloNaFolha("Baixa").boundsInRoot.top
        assertTrue("folha baixa não deve encostar no topo antes dos insets: $surfaceAntes", surfaceAntes > 100f * density)

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 40)

        assertEquals("Surface de folha baixa não deve deslocar com topoLivreDaFolha", surfaceAntes, folhaSurface().boundsInRoot.top, 1f)
        assertEquals("DragHandle de folha baixa não deve deslocar com topoLivreDaFolha", handleAntes, dragHandle().boundsInRoot.top, 1f)
        assertEquals("título de folha baixa não deve deslocar com topoLivreDaFolha", tituloAntes, tituloNaFolha("Baixa").boundsInRoot.top, 1f)
        assertEquals(
            "folha baixa não deve abrir vão branco acima do DragHandle",
            folhaSurface().boundsInRoot.top,
            dragHandle().boundsInRoot.top,
            1f,
        )
    }

    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
    @Test
    fun `controle negativo - folha baixa com contentWindowInsets Top abre vao acima do DragHandle`() {
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                contentWindowInsets = {
                    WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)
                        .union(BottomSheetDefaults.windowInsets)
                },
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Controle")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 40)

        val vaoPx = dragHandle().boundsInRoot.top - folhaSurface().boundsInRoot.top
        assertEquals("contentWindowInsets com Top deve abrir vão de 40dp acima do DragHandle", 40f * density, vaoPx, 2f)
    }

    @Test
    fun `controle negativo - folha alta sem topoLivreDaFolha invade statusBars e displayCutout`() {
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("SemProtecao")
                    Spacer(Modifier.height(600.dp))
                }
            }
        }

        aplicarInsetsTopo(statusDp = 48, cutoutDp = 20)
        assertTrue(
            "sem topoLivreDaFolha, o Surface alto deve invadir statusBars (top=${folhaSurface().boundsInRoot.top})",
            folhaSurface().boundsInRoot.top < 1f,
        )
    }

    @Test
    fun `folha alta com topoLivreDaFolha respeita quando statusBars e maior que displayCutout`() {
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("ComProtecao")
                    Spacer(Modifier.height(600.dp))
                }
            }
        }

        aplicarInsetsTopo(statusDp = 48, cutoutDp = 20)
        conferirTopoRespeitado("ModalBottomSheet alta", "ComProtecao", topoEsperadoDp = 48)
    }

    @Test
    fun `ClienteDetalheSheet em paisagem respeita statusBars e displayCutout no topo`() {
        val maria = cliente("Maria Silva", "(34) 99123-4567")
        val conv = conversa("m1", "Maria Silva", maria, paused = false)
        semear(listOf(maria), listOf(conv))
        val detalhe = detalheDe("Maria Silva", roboLigado = true)
        mostrar {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = listOf(maria),
                acoes = acoes,
                bindings = bindings,
                host = hostAgora(),
                onFechar = {},
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("ClienteDetalheSheet", "Maria Silva", topoEsperadoDp = 44)
    }

    @Test
    fun `ClienteEditarSheet em paisagem respeita statusBars e displayCutout no topo`() {
        val maria = cliente("Maria Silva", "(34) 99123-4567")
        semear(listOf(maria))
        mostrar {
            ClienteEditarSheet(
                cliente = maria,
                clientes = listOf(maria),
                nomeNoWhatsApp = "Maria Silva",
                conversasDoCliente = emptyList(),
                remocao = PodeRemover.Pode,
                zone = zone,
                nomesDosBairros = emptyMap(),
                db = db,
                acoes = acoes,
                host = hostAgora(),
                onFechar = {},
                onUsarCliente = {},
            )
        }

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("ClienteEditarSheet", "Editar cliente", topoEsperadoDp = 44)
    }

    @Test
    fun `AdegaStoreNameSheet em paisagem respeita statusBars e displayCutout no topo`() {
        mostrar {
            AdegaStoreNameSheet(
                settings = StoreSettings(storeName = "Adega Teste"),
                busy = false,
                onSaveSettings = { _, _, _, _ -> },
                onDismiss = {},
            )
        }

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("AdegaStoreNameSheet", "Nome da adega", topoEsperadoDp = 44)
    }

    @Test
    fun `CategoryEditSheet em paisagem respeita statusBars e displayCutout no topo`() {
        mostrar {
            CategoryEditSheet(
                db = db,
                host = hostAgora(),
                existing = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = {},
                onSaved = {},
            )
        }

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("CategoryEditSheet", "Nova categoria", topoEsperadoDp = 44)
    }

    @Test
    fun `OrderDetailSheet em paisagem respeita statusBars e displayCutout no topo`() {
        runBlocking {
            db.orders().insertOrder(testOrderEntity(id = "p1").copy(customerNameSnapshot = "Carlos Mendes"))
        }
        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = {},
            )
        }

        esperar("esperava OrderDetailSheet carregar pedido") { temTextoNaJanelaDeCima("Carlos Mendes") }
        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("OrderDetailSheet", "Carlos Mendes", topoEsperadoDp = 44)
    }

    @Test
    fun `OrderLoadErrorSheet em paisagem respeita statusBars e displayCutout no topo`() {
        runBlocking {
            db.orders().insertOrder(testOrderEntity(id = "p-erro").copy(customerNameSnapshot = "Ana Paula"))
        }
        db.openHelper.writableDatabase.execSQL("DROP TABLE order_items")
        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p-erro",
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = {},
            )
        }

        esperar("esperava OrderLoadErrorSheet aberta") { temTextoNaJanelaDeCima(ORDER_LOAD_FAILED_MESSAGE) }
        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("OrderLoadErrorSheet", ORDER_LOAD_FAILED_MESSAGE, topoEsperadoDp = 44)
    }

    @Test
    fun `ProductEditSheet e VariantSheet em paisagem respeitam statusBars e displayCutout no topo`() {
        val categoria = Category("cat-beer", "Cervejas", sortOrder = 1)
        val produto = Product("p1", categoria.id, "Heineken 350 ml", isAlcoholic = true, sortOrder = 1)
        val lata = ProductVariant("v1", produto.id, "Lata", naturalPriceCents = 650L, coldPriceCents = 690L, sortOrder = 0)
        runBlocking {
            val repo = RoomCatalogRepository(db)
            repo.saveCategory(categoria)
            repo.saveProduct(produto)
            repo.saveVariant(lata)
        }
        mostrar {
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

        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("ProductEditSheet", "Editar produto", topoEsperadoDp = 44)

        clicar("Lata")
        esperar("esperava VariantSheet aberta") {
            ShadowDialog.getShownDialogs().count { it.isShowing } >= 2 &&
                temTextoNaJanelaDeCima("QUAL EMBALAGEM?") &&
                tituloNaFolha("QUAL EMBALAGEM?").boundsInRoot.height > 0f &&
                temTextoNaJanelaDeCima("Lata") &&
                tituloNaFolha("Lata").boundsInRoot.height > 0f
        }
        val diagAntes = diagnosticarJanela("VariantSheet-antes", "Lata")
        aplicarInsetsTopo(statusDp = 32, cutoutDp = 44)
        conferirTopoRespeitado("VariantSheet", "Lata", topoEsperadoDp = 44, diagAntes = diagAntes)
        val qualEmbalagemBounds = tituloNaFolha("QUAL EMBALAGEM?").boundsInRoot
        assertTrue(
            "[VariantSheet] 'QUAL EMBALAGEM?' invadiu o topo: bounds=$qualEmbalagemBounds topoEsperado=${44 * density}",
            qualEmbalagemBounds.top >= 44 * density - 0.5f,
        )
    }
}

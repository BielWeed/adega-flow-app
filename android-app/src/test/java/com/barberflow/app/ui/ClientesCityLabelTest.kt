package com.barberflow.app.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.NeighborhoodEntity
import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ClientesScreen
import com.barberflow.app.screens.ScreenHost
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.time.ZoneId

/**
 * Tela Clientes: quem tem o endereço salvo como "Outro bairro" (o id sintético da taxa para o resto da cidade,
 * que nunca está na tabela de bairros) aparece com o rótulo "Outro bairro", e não sem bairro nenhum.
 * Clientes e endereços fictícios.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class ClientesCityLabelTest {
    private val zone = ZoneId.of("America/Sao_Paulo")

    private lateinit var db: AppDatabase
    private var controller: ActivityController<ClientesSheetBusyTestActivity>? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        controller = null
        ClientesSheetBusyTestActivity.contentProvider = null
        db.close()
    }

    private fun launch(content: @Composable () -> Unit): ClientesSheetBusyTestActivity {
        ClientesSheetBusyTestActivity.contentProvider = content
        val started = Robolectric.buildActivity(ClientesSheetBusyTestActivity::class.java).setup()
        controller = started
        settle()
        return started.get()
    }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            flushPendingLayout()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val activity = controller?.get() ?: return
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun texts(activity: ClientesSheetBusyTestActivity): List<String> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        val roots = windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
        check(roots.isNotEmpty()) { "Compose não montou" }
        fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
            yield(this@walk)
            children.forEach { yieldAll(it.walk()) }
        }
        return roots.flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
    }

    private fun ClientesSheetBusyTestActivity.shows(vararg expected: String) {
        var on = texts(this)
        var tries = 0
        while (expected.any { text -> on.none { it.contains(text) } } && tries++ < 40) {
            Thread.sleep(25)
            settle()
            on = texts(this)
        }
        for (text in expected) {
            assertTrue("esperava '$text' na tela; tem: $on", on.any { it.contains(text) })
        }
    }

    @Test
    fun `customer saved as Outro bairro shows that label and a registered neighborhood still shows its own name`() {
        runBlocking { db.store().upsertNeighborhood(NeighborhoodEntity("nb-centro", "Centro", 500L)) }
        val data = AppData(
            clients = listOf(
                ClientEntity(
                    id = "c1",
                    name = "Maria",
                    phone = "34991234567",
                    savedAddress = "Rua das Palmeiras, 123, Jardim",
                    savedReference = "portão azul",
                    savedNeighborhoodId = CITY_NEIGHBORHOOD_ID,
                ),
                ClientEntity(
                    id = "c2",
                    name = "Bruno",
                    phone = "34997023344",
                    savedAddress = "Rua das Flores, 45",
                    savedNeighborhoodId = "nb-centro",
                ),
            ),
            messagingBindings = emptyList(),
            botSettings = null,
            zone = zone,
        )

        val activity = launch {
            ClientesScreen(db = db, data = data, host = ScreenHost(busy = false, execute = {}, navigate = {}))
        }

        activity.shows(
            "Maria",
            "Rua das Palmeiras, 123, Jardim — portão azul · Outro bairro",
            "Bruno",
            "Rua das Flores, 45 · Centro",
        )
    }
}

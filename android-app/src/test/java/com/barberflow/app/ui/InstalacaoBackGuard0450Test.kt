package com.barberflow.app.ui

import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.OperationalApp
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.OperationalExecutionViewModel
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.isBackBlocked
import com.barberflow.app.screens.CopiaActions
import com.barberflow.app.screens.InstalacaoItemScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class InstalacaoBackGuard0450Test : ClientesHarness() {
    private var db: AppDatabase? = null

    @Before
    fun desligaAnimacoes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    @After
    fun limpaBanco() {
        // Destrói a Activity antes de fechar o banco em memória para encerrar coletas de Flow sem corrida.
        fechaHarness()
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

    private fun emptyCopiaActions(): CopiaActions = CopiaActions(
        restoreUri = null,
        onExport = {},
        onPickBackup = {},
        onRestoreDismiss = {},
        onRestoreConfirm = {},
        onEraseConfirmed = {},
    )

    private fun executionStateOf(activity: ComponentActivity): OperationalExecutionState =
        ViewModelProvider(
            activity,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    OperationalExecutionViewModel() as T
            },
        )[OperationalExecutionViewModel::class.java].state

    private fun findBackButton(): SemanticsNode =
        roots().asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Voltar")
                }
        } ?: error("nenhum botão 'Voltar' encontrado na tela; textos: ${texts()}")

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 120) {
            Thread.sleep(25)
            settle()
        }
        assertTrue("$description; textos: ${texts()}", condition())
    }

    @Test
    fun `isBackBlocked blocks COPIA and FUNCIONAMENTO only while busy`() {
        val blockedDestinations = listOf(
            Destination.InstalacaoItem(InstallItem.COPIA),
            Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO),
        )
        for (destination in blockedDestinations) {
            assertTrue("expected blocked while busy: $destination", isBackBlocked(busy = true, destination = destination))
            assertFalse("expected unblocked while idle: $destination", isBackBlocked(busy = false, destination = destination))
        }

        val unblockedDestinations = listOf(
            Destination.Instalacao,
            Destination.InstalacaoItem(InstallItem.ATIVACAO),
            Destination.InstalacaoItem(InstallItem.ATUALIZACOES),
            Destination.InstalacaoItem(InstallItem.AJUDA),
            Destination.Bateria,
            Destination.RoboGuia,
        ) + MainTab.entries.map { Destination.Tab(it) }
        for (destination in unblockedDestinations) {
            assertFalse("expected unblocked while busy: $destination", isBackBlocked(busy = true, destination = destination))
            assertFalse("expected unblocked while idle: $destination", isBackBlocked(busy = false, destination = destination))
        }
    }

    @Test(timeout = 30_000)
    fun `funcionamento item screen disables back arrow and ignores onBack while host is busy`() {
        val database = openInMemoryDb()
        var busy by mutableStateOf(false)
        var backCalls = 0

        mostrar {
            InstalacaoItemScreen(
                item = InstallItem.FUNCIONAMENTO,
                db = database,
                data = fakeAppData(),
                host = ScreenHost(
                    busy = busy,
                    execute = {},
                    navigate = {},
                ),
                copia = emptyCopiaActions(),
                onBack = { backCalls++ },
                backBlocked = false,
            )
        }
        awaitCondition("esperava tela Funcionamento carregada") {
            texts().contains("Como está o robô")
        }

        val initialBack = findBackButton()
        assertTrue("seta Voltar deve começar habilitada", initialBack.isEnabled())
        initialBack.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        assertEquals(1, backCalls)

        busy = true
        Snapshot.sendApplyNotifications()
        settle()
        val blockedBack = findBackButton()
        assertFalse("seta Voltar deve ficar desabilitada enquanto host.busy", blockedBack.isEnabled())
        blockedBack.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        assertEquals("onBack não pode rodar em FUNCIONAMENTO enquanto host.busy", 1, backCalls)

        busy = false
        Snapshot.sendApplyNotifications()
        settle()
        val reenabledBack = findBackButton()
        assertTrue("seta Voltar deve reabilitar quando host.busy termina", reenabledBack.isEnabled())
        reenabledBack.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        assertEquals(2, backCalls)
    }

    @Test(timeout = 30_000)
    fun `operational app blocks system back and header arrow on FUNCIONAMENTO while busy and navigates back when idle`() {
        val database = openInMemoryDb()
        val launched = mostrar {
            OperationalApp(
                db = database,
                initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO)),
            )
        }
        awaitCondition("esperava tela Funcionamento no OperationalApp") {
            texts().contains("Como está o robô") && texts().contains("Fuso horário da adega")
        }

        val execState = executionStateOf(launched)
        execState.onBusyChange(true)
        Snapshot.sendApplyNotifications()
        settle()

        val blockedBack = findBackButton()
        assertFalse("seta Voltar deve ficar desabilitada em FUNCIONAMENTO enquanto busy", blockedBack.isEnabled())
        blockedBack.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        mostra("Como está o robô", "Fuso horário da adega")
        naoMostra("Para o robô funcionar")

        launched.onBackPressedDispatcher.onBackPressed()
        settle()
        mostra("Como está o robô", "Fuso horário da adega")
        naoMostra("Para o robô funcionar")
        assertFalse(launched.isFinishing)

        execState.onBusyChange(false)
        Snapshot.sendApplyNotifications()
        settle()

        val reenabledBack = findBackButton()
        assertTrue("seta Voltar deve reabilitar ao fim de busy", reenabledBack.isEnabled())
        tocar(reenabledBack, "Voltar")
        awaitCondition("esperava voltar para Instalacao ao tocar em Voltar depois de liberar busy") {
            texts().contains("Para o robô funcionar")
        }
        naoMostra("Como está o robô")
        assertFalse(launched.isFinishing)
    }
}

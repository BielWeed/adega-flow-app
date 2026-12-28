package com.barberflow.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.EXPORT_PICKER_UNAVAILABLE_MESSAGE
import com.barberflow.app.OperationalApp
import com.barberflow.app.PICK_BACKUP_UNAVAILABLE_MESSAGE
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class OperationalAppFilePickerGuardTest : ClientesHarness() {
    private var db: AppDatabase? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("onboarding", Context.MODE_PRIVATE).edit()
            .putBoolean("completed", true)
            .commit()
        context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE).edit()
            .clear()
            .commit()
        BancoDanificado.resetForTest()
    }

    @After
    fun tearDown() {
        fechaHarness()
        BancoDanificado.resetForTest()
        db?.close()
        db = null
    }

    private fun openDb(): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .build()
            .also {
                it.openHelper.writableDatabase
                db = it
            }
    }

    @Test(timeout = 30_000)
    fun `operational app guards export and restore pickers against double tap and blocks erase while in flight`() {
        val database = openDb()
        val launched = mostrar {
            OperationalApp(
                db = database,
                initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.COPIA)),
            )
        }
        mostra("Fazer cópia agora", "Restaurar cópia")

        clicar("Restaurar cópia")
        val firstPicker = shadowOf(launched).nextStartedActivityForResult
        assertNotNull("primeiro toque deve abrir seletor de cópia", firstPicker)

        // Segundo toque antes de ON_RESUME/callback não abre outro seletor.
        clicar("Fazer cópia agora")
        assertNull("segundo seletor não pode abrir enquanto primeiro está em voo", shadowOf(launched).nextStartedActivityForResult)

        // "Apagar dados do aparelho" fica bloqueado enquanto o seletor está em voo.
        clicar("Apagar dados do aparelho")
        naoMostra("Apagar dados deste aparelho?")

        // Liberação por ON_RESUME destrava nova abertura.
        val lifecycle = launched.lifecycle as LifecycleRegistry
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        settle()

        clicar("Fazer cópia agora")
        val exportPicker = shadowOf(launched).nextStartedActivityForResult
        assertNotNull("após ON_RESUME deve permitir abrir exportar", exportPicker)

        // Callback com cancelamento (uri = null) também libera a guarda.
        shadowOf(launched).receiveResult(exportPicker.intent, Activity.RESULT_CANCELED, Intent())
        settle()

        clicar("Apagar dados do aparelho")
        mostra("Apagar dados deste aparelho?")

        // Resultado atrasado de restaurar fecha eraseDialog sem empilhar.
        shadowOf(launched).receiveResult(
            firstPicker.intent,
            Activity.RESULT_OK,
            Intent().setData(Uri.parse("content://adegaflow/copia.json")),
        )
        settle()
        mostra("Restaurar substitui os dados atuais da adega. Continuar?")
        naoMostra("Apagar dados deste aparelho?")
    }

    @Test(timeout = 30_000)
    fun `operational app releases file picker guard when picker is unavailable`() {
        val database = openDb()
        var failCount = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    failCount++
                    throw ActivityNotFoundException("sem seletor")
                }
            }
        }
        mostrar {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                OperationalApp(
                    db = database,
                    initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.COPIA)),
                )
            }
        }
        mostra("Fazer cópia agora", "Restaurar cópia")

        clicar("Fazer cópia agora")
        mostra(EXPORT_PICKER_UNAVAILABLE_MESSAGE)
        assertEquals(1, failCount)

        // Guarda precisa já estar liberada para permitir nova tentativa em seguida.
        clicar("Restaurar cópia")
        mostra(PICK_BACKUP_UNAVAILABLE_MESSAGE)
        assertEquals(2, failCount)
    }
}

package com.barberflow.app.instalacao

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

class RoboGuiaRecoveryTestActivity : ComponentActivity() {
    override fun shouldShowRequestPermissionRationale(permission: String): Boolean = rationaleEnabled

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(conteudo)
        setContent { BarberTheme { content() } }
    }

    companion object {
        var conteudo: (@Composable () -> Unit)? = null
        var rationaleEnabled: Boolean = false
    }
}

private class ControllablePermissionRegistry : ActivityResultRegistry() {
    var launches: Int = 0
    var lastRequestCode: Int? = null

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        launches += 1
        lastRequestCode = requestCode
    }

    fun deliverPermissionResult(granted: Boolean) {
        val code = requireNotNull(lastRequestCode) { "nenhum pedido de permissão pendente" }
        dispatchResult(code, granted)
    }
}

/**
 * Cobertura do achado 4 da Frente 20:
 * - `aguardandoAvisos` não fica preso como `true` para sempre se o callback do `ActivityResultCallback`
 *   se perder após morte de processo;
 * - mas preserva a janela curta após `ON_RESUME` para não abrir o diálogo duas vezes nem ignorar o
 *   callback que chega logo depois da retomada.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class RoboGuiaAvisosRecoveryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private var controller: ActivityController<RoboGuiaRecoveryTestActivity>? = null
    private var keysDir: File? = null

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        RoboGuiaRecoveryTestActivity.rationaleEnabled = false
        prepareReadyRobotWithoutPermission()
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        RoboGuiaRecoveryTestActivity.conteudo = null
        RoboGuiaRecoveryTestActivity.rationaleEnabled = false
        ActivationRuntime.resetForTest()
        MessagingSettings(context).clearLocalData()
        keysDir?.deleteRecursively()
        keysDir = null
        db.close()
    }

    private fun prepareReadyRobotWithoutPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        keysDir = File(context.cacheDir, "test-keys-${System.nanoTime()}").apply { mkdirs() }
        val keys = TestKeys(requireNotNull(keysDir))
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val activationController = ActivationRuntime.newController(context, keys.verifier)
        runBlocking {
            activationController.initialize()
            assertEquals(ActivationResult.ACTIVATED, activationController.activate(keys.issuer().issue(deviceId)))
            db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
        }
        ActivationRuntime.setForTest(activationController)
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
        )
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = WHATSAPP_BUSINESS_PACKAGE
                applicationInfo = ApplicationInfo().apply {
                    packageName = WHATSAPP_BUSINESS_PACKAGE
                    enabled = true
                }
            },
        )
        MessagingSettings(context).apply {
            clearLocalData()
            operationalEnabled = true
            setListenerConnected(true)
            paused = true
        }
    }

    private fun mountWith(
        registry: ControllablePermissionRegistry,
        savedState: Bundle? = null,
    ): ActivityController<RoboGuiaRecoveryTestActivity> {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        RoboGuiaRecoveryTestActivity.conteudo = {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                RoboGuiaScreen(
                    db = db,
                    onBack = {},
                    onCadastrarLoja = {},
                )
            }
        }
        val started = Robolectric.buildActivity(RoboGuiaRecoveryTestActivity::class.java)
            .create(savedState)
            .start()
            .resume()
            .visible()
        controller = started
        idleOnly()
        return started
    }

    private fun idleOnly() {
        shadowOf(Looper.getMainLooper()).idle()
        flushPendingLayout()
        shadowOf(Looper.getMainLooper()).idle()
        flushPendingLayout()
    }

    private fun awaitShowingWithoutAdvancingClock(expected: String) {
        var tries = 0
        while (texts().none { it == expected } && tries++ < 150) {
            Thread.sleep(10)
            idleOnly()
        }
        assertTrue("esperava '$expected'; tem=${texts()}", texts().any { it == expected })
    }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 150) {
            Thread.sleep(10)
            settle(20L)
        }
        assertTrue(message, condition())
    }

    private fun settle(advanceMs: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(advanceMs))
        flushPendingLayout()
        shadowOf(Looper.getMainLooper()).idle()
        flushPendingLayout()
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val active = controller?.get() ?: return
        findRoot(active.window.decorView)?.measureAndLayoutForTest()
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun nodes(): List<SemanticsNode> {
        val active = requireNotNull(controller).get()
        val root = requireNotNull(findRoot(active.window.decorView)).semanticsOwner.rootSemanticsNode
        fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
            yield(this@walk)
            children.forEach { yieldAll(it.walk()) }
        }
        return root.walk().toList()
    }

    private fun texts(): List<String> =
        nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun click(label: String, settleMs: Long = 50L) {
        val target = nodes().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        } ?: error("nenhum botão '$label'; tem=${texts()}")
        assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
        if (settleMs > 0L) settle(settleMs) else idleOnly()
    }

    @Test
    fun `shouldScheduleAwaitingAlertsRecovery runs only when awaiting, not launching, and resumed`() {
        assertTrue(
            shouldScheduleAwaitingAlertsRecovery(
                aguardandoAvisos = true,
                perguntandoAvisos = false,
                resumed = true,
            ),
        )
        assertFalse(
            shouldScheduleAwaitingAlertsRecovery(
                aguardandoAvisos = true,
                perguntandoAvisos = true,
                resumed = true,
            ),
        )
        assertFalse(
            shouldScheduleAwaitingAlertsRecovery(
                aguardandoAvisos = true,
                perguntandoAvisos = false,
                resumed = false,
            ),
        )
        assertFalse(
            shouldScheduleAwaitingAlertsRecovery(
                aguardandoAvisos = false,
                perguntandoAvisos = false,
                resumed = true,
            ),
        )
    }

    @Test
    fun `aguardandoAvisos clears after ON_RESUME grace when process death drops the permission callback`() {
        val firstRegistry = ControllablePermissionRegistry()
        val first = mountWith(firstRegistry)
        awaitShowingWithoutAdvancingClock("Ligar o robô agora")
        assertEquals(0, RobotWatchState(context).permissionRequests)
        assertTrue(texts().contains(AVISO_PERGUNTA_NOTIFICACAO))

        click("Ligar o robô agora")
        assertEquals(1, firstRegistry.launches)
        assertEquals(1, RobotWatchState(context).permissionRequests)

        // Salva o estado da tela como na morte de processo (sem entregar resultado ao callback).
        val saved = Bundle()
        first.pause().stop().saveInstanceState(saved).destroy()
        controller = null

        // Após a primeira negativa/pedido o Android ainda deixa perguntar via rationale.
        RoboGuiaRecoveryTestActivity.rationaleEnabled = true
        val secondRegistry = ControllablePermissionRegistry()
        mountWith(secondRegistry, savedState = saved)
        awaitShowingWithoutAdvancingClock("Ligar o robô agora")
        assertTrue(texts().contains(AVISO_PERGUNTA_NOTIFICACAO))

        // Dentro da graça após ON_RESUME, o botão ainda evita disparar um segundo diálogo.
        click("Ligar o robô agora", settleMs = 0L)
        assertEquals(0, secondRegistry.launches)

        // Passada a graça em RESUMED sem callback, aguardandoAvisos destrava e o toque volta a funcionar.
        settle(AGUARDANDO_AVISOS_RESUME_GRACE_MS + 150L)
        click("Ligar o robô agora")
        assertEquals(1, secondRegistry.launches)
    }

    @Test
    fun `callback arriving shortly after ON_RESUME still turns robot on without opening dialog twice`() {
        val registry = ControllablePermissionRegistry()
        val active = mountWith(registry)
        awaitShowingWithoutAdvancingClock("Ligar o robô agora")
        assertEquals(0, RobotWatchState(context).permissionRequests)

        click("Ligar o robô agora")
        assertEquals(1, registry.launches)

        active.pause()
        settle(50L)
        active.resume()
        settle(100L)

        // Ainda dentro da janela de graça: callback atrasado liga o robô e não pede permissão de novo.
        registry.deliverPermissionResult(granted = false)
        awaitCondition("o robô deveria ter sido ligado mesmo após ON_RESUME antes do callback") {
            !MessagingSettings(context).paused
        }

        assertEquals(1, registry.launches)
        assertEquals(1, RobotWatchState(context).permissionRequests)
    }
}

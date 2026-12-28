package com.barberflow.app.instalacao

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.diagnostics.DiagnosticOutboxCounts
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.ui.ClientesHarness
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class InstalacaoStatusA11y05101Test : ClientesHarness() {
    @get:Rule
    val temporary = TemporaryFolder()

    private val activeRobot = RobotStatus(
        licensed = true,
        notificationPermission = true,
        listenerConnected = true,
        operationalConsent = true,
        paused = false,
        whatsappBusinessInstalled = true,
        storeRegistered = true,
    )

    private val cleanOutbox = DiagnosticOutboxCounts(
        pending = 0L,
        sent = 0L,
        failed = 0L,
        uncertain = 0L,
        cancelled = 0L,
        unknown = 0L,
    )

    @After
    fun resetRuntime() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivationRuntime.resetForTest()
        MessagingSettings(context).apply {
            clearLocalData()
            setListenerConnected(false)
        }
    }

    @Test
    fun `buildFuncionamentoStatusLines exposes unknown_replies and inconsistent_diagnostic unless diagnostic failed`() {
        val oneUnknown = buildFuncionamentoStatusLines(
            robot = activeRobot,
            outbox = cleanOutbox.copy(unknown = 1L),
            batteryRestricted = false,
        )
        assertEquals(
            FuncionamentoStatusLine(
                id = "unknown_replies",
                text = "1 registro de resposta não reconhecido — confira em Ferramentas de suporte",
                tone = FuncionamentoStatusTone.ATTENTION,
            ),
            oneUnknown.firstOrNull { it.id == "unknown_replies" },
        )

        val manyUnknown = buildFuncionamentoStatusLines(
            robot = activeRobot,
            outbox = cleanOutbox.copy(unknown = 3L),
            batteryRestricted = false,
        )
        assertEquals(
            FuncionamentoStatusLine(
                id = "unknown_replies",
                text = "3 registros de resposta não reconhecidos — confira em Ferramentas de suporte",
                tone = FuncionamentoStatusTone.ATTENTION,
            ),
            manyUnknown.firstOrNull { it.id == "unknown_replies" },
        )

        val negUncertain = buildFuncionamentoStatusLines(
            robot = activeRobot,
            outbox = cleanOutbox.copy(uncertain = -1L),
            batteryRestricted = false,
        )
        assertEquals(
            FuncionamentoStatusLine(
                id = "inconsistent_diagnostic",
                text = "Diagnóstico inconsistente — atualize em Ferramentas de suporte",
                tone = FuncionamentoStatusTone.ATTENTION,
            ),
            negUncertain.firstOrNull { it.id == "inconsistent_diagnostic" },
        )

        val negUnknown = buildFuncionamentoStatusLines(
            robot = activeRobot,
            outbox = cleanOutbox.copy(unknown = -2L),
            batteryRestricted = false,
        )
        assertNotNull(negUnknown.firstOrNull { it.id == "inconsistent_diagnostic" })

        val failed = buildFuncionamentoStatusLines(
            robot = activeRobot,
            outbox = cleanOutbox.copy(uncertain = -1L, unknown = 2L),
            batteryRestricted = false,
            diagnosticFailed = true,
        )
        assertTrue(failed.none { it.id == "unknown_replies" || it.id == "inconsistent_diagnostic" || it.id == "uncertain_replies" })
    }

    @Test
    fun `InstalacaoSummaryCard exposes polite liveRegion`() {
        val summary = InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Confira o robô nas configurações.",
        )
        mostrar {
            InstalacaoSummaryCard(summary = summary, onAction = {})
        }
        val matching = allNodes().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Atenção" }
                }
        }
        assertNotNull("InstalacaoSummaryCard deve expor LiveRegionMode.Polite", matching)
    }

    @Test
    fun `readEtapasPendentes keeps parity when manually paused vs active and marks ROBO when operationalEnabled is false`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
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
        shadowOf(context.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(context.packageName, true)
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault-${System.nanoTime()}"))
        val token = keys.issuer().issue(deviceId)
        ActivationRuntime.setForTest(
            ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
        )

        val settings = MessagingSettings(context)
        settings.operationalEnabled = true
        settings.setListenerConnected(true)
        settings.paused = false
        assertEquals(emptyList<EtapaInstalacao>(), readEtapasPendentes(context))

        settings.paused = true
        assertEquals(emptyList<EtapaInstalacao>(), readEtapasPendentes(context))

        settings.operationalEnabled = false
        assertEquals(listOf(EtapaInstalacao.ROBO), readEtapasPendentes(context))
    }

    @Test
    fun `rememberEtapasPendentes returns null instead of emptyList on read exception`() {
        val moduleDir = listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val source = File(moduleDir, "src/main/java/com/barberflow/app/instalacao/InstalacaoComponents.kt")
            .readText()
            .replace("\r\n", "\n")
        val block = source
            .substringAfter("internal fun rememberEtapasPendentes(): List<EtapaInstalacao>? {")
            .substringBefore("delay(1_500L)")
        assertTrue("catch deve retornar null para não simular conclusão falsa", block.contains("catch (_: Exception) {\n                    null"))
        assertFalse("catch não pode retornar emptyList()", block.contains("emptyList()"))
    }
}

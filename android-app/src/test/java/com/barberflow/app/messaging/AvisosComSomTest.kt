package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationPlan
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.update.SharedPrefsUpdateCheckStore
import com.barberflow.app.update.UpdateNotification
import com.barberflow.app.update.VerifiedUpdate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Android 16: com um aviso do app já na bandeja, o próximo aviso SEM grupo sai mudo (medido em 24/12/2026). Aqui se confere o
 * que o app entrega ao sistema; se o som sai mesmo, só o ensaio num Android 16 responde.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AvisosComSomTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val sdkReal = Build.VERSION.SDK_INT
    private val originalBlindWindowBackground = BlindWindowNotice.background

    // O Robolectric desta versão vai até o Android 15: o número do Android 16 é posto à mão.
    private fun android(sdk: Int) = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)

    @Before fun preparar() {
        listOf("trial_reminder", "paid_reminder", "messaging_safety", "robot_watch", SharedPrefsUpdateCheckStore.PREFS_NAME).forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        BlindWindowNotice.background = { it.run() }
        manager.cancelAll()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        MessagingSettings(context).apply { operationalEnabled = true; paused = false }
    }

    @After fun devolver() {
        android(sdkReal)
        manager.cancelAll()
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = originalBlindWindowBackground
    }

    private fun pedido(tipo: OrderNoticeKind = OrderNoticeKind.CREATED, id: String = "p1"): Notification {
        var saiu: Notification? = null
        val aviso = OrderNotice(tipo, id, 14, "Ana Paula", 6990L, "Centro")
        assertTrue(OrderAlerts(context) { _, _, notification -> saiu = notification }.raise(aviso))
        return requireNotNull(saiu)
    }

    private fun loja(mudo: Boolean): Notification {
        var saiu: Notification? = null
        assertTrue(StoreRequestAlerts(context) { _, _, n -> saiu = n }.raise("wa:x", "Ana Paula", silent = mudo, notUnderstoodReturnsAt = null))
        return requireNotNull(saiu)
    }

    private fun todosQueTocam(): Map<String, Notification> {
        val saida = linkedMapOf<String, Notification>()
        saida["pedido novo"] = pedido()
        saida["pedido cancelado"] = pedido(OrderNoticeKind.CANCELLED)
        saida["cliente pediu a loja"] = loja(mudo = false)

        assertTrue(BlindWindowNotice(context).record(1L, "wa:y", "Marcos Silva"))
        ShadowLooper.idleMainLooper(BlindWindowNotice.POST_DELAY_MS, TimeUnit.MILLISECONDS)
        saida["clientes sem resposta"] = requireNotNull(shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        assertTrue(RobotAlerts(context) { _, n -> saida["robô parado"] = n }.raise(RobotAlertKind.DESCONECTADO))
        RobotAlerts(context).raiseDataDamaged()
        saida["dados danificados"] = requireNotNull(shadowOf(manager).getNotification(RobotAlerts.DATA_DAMAGED_ID))

        val fim = Instant.parse("2026-12-27T02:59:59Z")
        val id = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val teste = ActivationView(
            initialized = true, deviceCode = "ABCD-EFGH", activated = true, problem = null,
            plan = ActivationPlan.TRIAL, trialExpiresAt = fim, trialLicenseId = id,
        )
        assertTrue(TrialReminder(context, zone = { saoPaulo }) { _, n -> saida["teste acabando"] = n }.notifyIfDue(teste, fim.minus(Duration.ofHours(30))))
        val pago = ActivationView(
            initialized = true, deviceCode = "ABCD-EFGH", activated = true, problem = null,
            plan = ActivationPlan.PAID, expiresAt = fim, licenseId = id,
        )
        assertTrue(PaidReminder(context, zone = { saoPaulo }) { _, n -> saida["plano acabando"] = n }.notifyIfDue(pago, fim.minus(Duration.ofHours(30))))

        val versao = VerifiedUpdate(99, "9.9.9", "https://updates.example.test/v99.apk", "a".repeat(64), 1_900_000_000_000L)
        assertTrue(
            UpdateNotification(context, notifier = { _, n -> saida["versão nova"] = n })
                .notifyIfNew(versao, installedVersionCode = 1, manifestIssuedAt = 5L),
        )
        assertEquals("os nove avisos que tocam", 9, saida.size)
        return saida
    }

    @Test fun `no Android 16 todo aviso que toca sai no mesmo grupo e sem resumo`() {
        android(36)
        todosQueTocam().forEach { (nome, aviso) ->
            assertEquals(nome, "adega_avisos", aviso.group)
            assertEquals("$nome: quem toca e o proprio aviso", Notification.GROUP_ALERT_CHILDREN, aviso.groupAlertBehavior)
            assertEquals("$nome: nao e resumo", 0, aviso.flags and Notification.FLAG_GROUP_SUMMARY)
        }
    }

    @Test fun `ate o Android 15 nenhum aviso ganha grupo`() {
        todosQueTocam().forEach { (nome, aviso) -> assertNull(nome, aviso.group) }
    }

    @Test fun `aviso repetido do mesmo cliente continua sem som no Android 16`() {
        android(36)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, loja(mudo = true).groupAlertBehavior)
    }

    @Test fun `pedido novo vai como alarme no Android 15 em diante com o nao perturbe desligado`() {
        assertEquals(NotificationCompat.CATEGORY_ALARM, pedido().category)
        android(36)
        assertEquals(NotificationCompat.CATEGORY_ALARM, pedido().category)
    }

    @Test fun `com o nao perturbe ligado ou desconhecido o pedido novo nunca vira alarme`() {
        listOf(
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
        ).forEach { filtro ->
            // O celular simulado guarda o valor como veio, inclusive "desconhecido".
            manager.setInterruptionFilter(filtro)
            assertEquals("filtro $filtro", NotificationCompat.CATEGORY_EVENT, pedido().category)
        }
    }

    @Test fun `antes do Android 15 e nos outros avisos nada vira alarme`() {
        assertEquals(NotificationCompat.CATEGORY_EVENT, pedido(OrderNoticeKind.CANCELLED).category)
        assertFalse(todosQueTocam().filterKeys { it != "pedido novo" }.values.any { it.category == NotificationCompat.CATEGORY_ALARM })
        android(34)
        assertEquals(NotificationCompat.CATEGORY_EVENT, pedido().category)
    }

    /** Aviso novo no código: ou entra no grupo, ou é declarado aqui como sem som (ou versão da tela bloqueada, que não toca). */
    @Test fun `aviso novo no codigo precisa entrar no grupo`() {
        val pasta = File(System.getProperty("user.dir"), "src/main/java").takeIf { it.isDirectory }
            ?: File(System.getProperty("user.dir"), "android-app/src/main/java")
        val contagem = pasta.walkTopDown().filter { it.extension == "kt" }.mapNotNull { arquivo ->
            val texto = arquivo.readText()
            val criados = Regex("""Notification(Compat)?\.Builder\(""").findAll(texto).count()
            val noGrupo = Regex("""\.noGrupoDosAvisos\(\)""").findAll(texto).count() - if (arquivo.name == "AvisosComSom.kt") 1 else 0
            if (criados == 0) null else arquivo.name to (criados to noGrupo)
        }.toMap()
        assertEquals(
            mapOf(
                "BatteryReminder.kt" to (1 to 0), // sem som
                "BlindWindowNotice.kt" to (2 to 1),
                "OwnerNotices.kt" to (2 to 1),
                "PaidReminder.kt" to (1 to 1),
                "RoboLigadoService.kt" to (1 to 0), // aviso fixo, sem som
                "RobotAlerts.kt" to (2 to 2),
                "StoreRequestAlerts.kt" to (2 to 1),
                "TrialReminder.kt" to (1 to 1),
                "UpdateNotification.kt" to (1 to 1),
            ),
            contagem.toSortedMap().toMap(),
        )
    }
}

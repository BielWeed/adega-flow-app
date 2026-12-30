package com.barberflow.app.adega.ui

import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.ShellTestActivity
import com.barberflow.app.ui.RAPID_TAP_MS
import com.barberflow.app.ui.rapidTapClock
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class AdegaScreenTest : ShellHarness() {

    private fun launchAdega(): ShellTestActivity {
        return launch(AppNavigationState().navigate(Destination.Tab(MainTab.ADEGA)))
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

    private fun ShellTestActivity.setText(label: String, value: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.SetText) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")
        val ok = node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        check(ok) { "o campo '$label' recusou o texto '$value'" }
        settle()
    }

    private fun ShellTestActivity.clickByContentDescription(description: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(description)
                }
        } ?: error("nenhum controle '$description' na tela; textos: ${texts(this)}")
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "o controle '$description' recusou o toque" }
        settle()
    }

    private fun ShellTestActivity.toggleState(label: String): ToggleableState? =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsProperties.ToggleableState) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        }?.config?.getOrNull(SemanticsProperties.ToggleableState)

    private fun ShellTestActivity.isSelected(label: String): Boolean =
        roots(this).asReversed().flatMap { it.walk().toList() }.any { node ->
            node.config.getOrNull(SemanticsProperties.Selected) == true &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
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
    fun `shows png rows with stored values`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    storeName = "Adega do Zé",
                    minOrderCents = 3000L,
                    estimatedDeliveryMinMinutes = 30,
                    estimatedDeliveryMaxMinutes = 45,
                    useSchedule = true,
                    alcoholCutoffEnabled = false,
                    acceptPix = true,
                    pixKey = "adega@exemplo.com",
                    acceptCardOnDelivery = true,
                    acceptCash = true,
                    newNumberPixFirst = false,
                ),
            )
            val fees = listOf(500L, 600L, 700L, 800L, 900L, 1000L, 1100L, 1200L)
            fees.forEachIndexed { index, fee ->
                repo.saveNeighborhood(
                    Neighborhood(
                        id = "b-${index + 1}",
                        name = "Bairro ${index + 1}",
                        deliveryFeeCents = fee,
                        sortOrder = index + 1,
                        active = true,
                    ),
                )
            }
            (1..7).forEach { day ->
                repo.saveHours(
                    StoreHours(
                        id = "h-$day",
                        dayOfWeek = day,
                        openMinute = 17 * 60,
                        closeMinute = 2 * 60,
                    ),
                )
            }
        }

        val activity = launchAdega()

        activity.shows(
            "ADEGA DO ZÉ",
            "Sua adega",
            "Instalação",
            "ENTREGA E RETIRADA",
            "Retirada na loja",
            "Bairros e taxas",
            "8 bairros · R$ 5 a 12",
            "Pedido mínimo",
            "R$ 30",
            "Tempo de entrega",
            "30 a 45 min",
            "PAGAMENTO",
            "Pix com a chave da loja",
            "Cartão na maquininha",
            "Dinheiro com troco",
            "Cliente novo paga Pix antes",
            "HORÁRIO E SEGURANÇA",
            "Horário de funcionamento",
            "17h às 2h",
            "Parar álcool a partir de",
            "Desligado",
            "LOJA E MENSAGENS",
            "Nome da adega",
            "Mensagens com emojis",
        )
        activity.doesNotShow("Cadastre a loja para o robô começar a responder")
    }

    @Test
    fun `test robot row opens the simulator`() {
        val activity = launchAdega()
        activity.shows("Testar o robô", "Conversa de mentira")
        activity.click("Conversa de mentira")
        activity.shows("Adega do Zé · exemplo", "Fechar")
    }

    @Test
    fun `pix first cannot be turned on without key`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Cliente novo paga Pix antes")

        activity.click("Cliente novo paga Pix antes")

        activity.shows("Para exigir Pix antes, ligue o Pix e cadastre a chave.")
        assertEquals(ToggleableState.Off, activity.toggleState("Cliente novo paga Pix antes"))
        assertFalse(runBlocking { repo.settings().newNumberPixFirst })
    }

    @Test
    fun `the saved pix key shows under its name`() {
        val activity = launchAdega()
        activity.shows("Toque para cadastrar a chave")
        runBlocking { RoomStoreRepository(db).saveSettings(StoreSettings(acceptPix = true, pixKey = "adega@exemplo.com")) }
        activity.shows("Chave: adega@exemplo.com")
    }

    @Test
    fun `turning pix off also turns pix first off`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    acceptPix = true,
                    pixKey = "adega@exemplo.com",
                    newNumberPixFirst = true,
                ),
            )
        }

        val activity = launchAdega()
        activity.shows("Pix com a chave da loja", "Cliente novo paga Pix antes")

        activity.clickByContentDescription("Ativar Pix com a chave da loja")

        activity.shows("Cliente novo paga Pix antes foi desligado: sem Pix não dá para exigir.")
        val saved = awaitDb({ repo.settings() }, { !it.acceptPix && !it.newNumberPixFirst })
        assertFalse(saved.acceptPix)
        assertFalse(saved.newNumberPixFirst)
    }

    @Test
    fun `pix key with holder is saved normalized`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Pix com a chave da loja")

        activity.click("Pix com a chave da loja")
        activity.shows("Chave Pix", "Nome do titular", "Salvar")

        activity.setText("Chave Pix", "chave-invalida")
        activity.click("Salvar")
        activity.shows("Chave Pix inválida.")
        assertEquals("", runBlocking { repo.settings().pixKey })

        activity.setText("Chave Pix", "(34) 99999-0000")
        activity.setText("Nome do titular", "José da Silva")
        activity.shows("Celular: +5534999990000")
        activity.click("Salvar")

        val saved = awaitDb({ repo.settings() }, { it.pixKey == "+5534999990000" })
        assertEquals("+5534999990000", saved.pixKey)
        assertEquals("José da Silva", saved.pixHolderName)
        assertTrue(saved.acceptPix)
    }

    private val landlineNotice =
        "Telefone fixo não é chave Pix: o banco só aceita celular. Digite o celular com DDD, assim: (34) 99999-1234, ou use outra chave."

    @Test
    fun `landline is refused as pix key and the reason is shown`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.click("Pix com a chave da loja")
        activity.setText("Chave Pix", "(34) 3210-1234")
        activity.click("Salvar")

        Thread.sleep(200)
        settle()
        assertEquals("", runBlocking { repo.settings().pixKey })
        activity.shows(landlineNotice)
    }

    @Test
    fun `landline saved by an old version is not accepted again and is explained on open`() {
        val repo = RoomStoreRepository(db)
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = true, pixKey = "+553432101234", pixHolderName = "José da Silva")) }
        val activity = launchAdega()
        activity.shows("Telefone fixo não recebe Pix. Toque aqui para trocar a chave.")
        activity.click("Pix com a chave da loja")
        activity.shows(landlineNotice)

        activity.setText("Nome do titular", "Maria da Silva")
        activity.click("Salvar")
        Thread.sleep(200)
        settle()
        assertEquals("José da Silva", runBlocking { repo.settings().pixHolderName })

        activity.setText("Chave Pix", "(34) 99999-0000")
        activity.click("Salvar")
        val saved = awaitDb({ repo.settings() }, { it.pixKey == "+5534999990000" })
        assertEquals("+5534999990000", saved.pixKey)
        assertTrue(saved.acceptPix)
        Thread.sleep(200)
        settle()
        assertFalse(texts(activity).any { it.contains("Telefone fixo") })
    }

    @Test
    fun `turning pix on with a saved landline asks for another key`() {
        val repo = RoomStoreRepository(db)
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = false, pixKey = "+553432101234")) }
        val activity = launchAdega()
        activity.shows("Pix com a chave da loja")

        activity.clickByContentDescription("Ativar Pix com a chave da loja")
        Thread.sleep(200)
        settle()

        assertFalse(runBlocking { repo.settings().acceptPix })
        activity.shows(landlineNotice)
    }

    @Test
    fun `old saved phone that is not a cellphone warns and a plain cpf does not`() {
        val repo = RoomStoreRepository(db)
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = true, pixKey = "+553478121234")) }
        val activity = launchAdega()
        activity.shows("Este telefone não recebe Pix. Toque aqui para trocar a chave.")
        activity.click("Pix com a chave da loja")
        activity.shows("Chave Pix inválida.")
        activity.setText("Nome do titular", "Maria da Silva")
        activity.click("Salvar")
        Thread.sleep(200)
        settle()
        assertEquals("", runBlocking { repo.settings().pixHolderName })

        listOf("+552399991234", "+553432101234").forEach { assertTrue(it, savedPixKeyNeedsChange(it)) }
        listOf("", "+5534999991234", "111.444.777-35", "11144477735", "adega@exemplo.com", "+15551234567")
            .forEach { assertFalse(it, savedPixKeyNeedsChange(it)) }
    }

    @Test
    fun `saved phone with plus and another country warns that 55 may be missing but can still be saved`() {
        val repo = RoomStoreRepository(db)
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = true, pixKey = "+34999991234")) }
        val activity = launchAdega()
        activity.shows("Confira a chave Pix: pode estar faltando o 55. Toque aqui.")
        activity.click("Pix com a chave da loja")
        activity.shows(
            "Confira a chave Pix: pode estar faltando o 55. Hoje ela é +34999991234, um telefone de outro país. " +
                "Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234.",
        )

        activity.setText("Nome do titular", "Maria da Silva")
        activity.click("Salvar")
        val saved = awaitDb({ repo.settings() }, { it.pixHolderName == "Maria da Silva" })
        assertEquals("celular de outro país pode ser certo: não prende a loja", "+34999991234", saved.pixKey)
        assertEquals("Maria da Silva", saved.pixHolderName)

        listOf("", "+5534999991234", "+553432101234", "111.444.777-35", "adega@exemplo.com", "+15551234567", "+34612345678")
            .forEach { assertFalse(it, savedPixKeyMayMiss55(it)) }
    }

    @Test
    fun `emoji switch writes enxuto preset`() {
        val activity = launchAdega()
        activity.shows("Mensagens com emojis")

        activity.click("Mensagens com emojis")
        val disabled = awaitDb(
            { db.dao().conversationPreferences() },
            { it != null && it.stylePresetId == "ENXUTO" },
        )
        assertEquals("ENXUTO", disabled?.stylePresetId)

        activity.awaitEnabled("Mensagens com emojis")
        activity.click("Mensagens com emojis")
        val enabled = awaitDb(
            { db.dao().conversationPreferences() },
            { it != null && it.stylePresetId == "PADRAO" },
        )
        assertEquals("PADRAO", enabled?.stylePresetId)
    }

    @Test
    fun `overnight shift is saved`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Horário de funcionamento")

        activity.click("Horário de funcionamento")
        activity.shows("Seguir horário", "+ Turno")

        activity.click("+ Turno")
        activity.shows("Novo turno", "Dia", "ABRE", "FECHA", "Hora de abrir")

        activity.clickByContentDescription("Sexta")
        activity.click("17")
        activity.shows("Hora de fechar")
        assertTrue(activity.isSelected("FECHA"))
        activity.click("02")
        activity.shows("dia seguinte")
        activity.click("Salvar")

        val hours = awaitDb({ repo.hours() }, { it.size == 1 })
        assertEquals(1, hours.size)
        val shift = hours.single()
        assertEquals(5, shift.dayOfWeek)
        assertEquals(1020, shift.openMinute)
        assertEquals(120, shift.closeMinute)
        assertTrue(shift.crossesMidnight)
    }

    @Test
    fun `turning the schedule on opens a store that was closed, and turning it back leaves it as it was`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveHours(StoreHours(id = "h-sexta", dayOfWeek = 5, openMinute = 17 * 60, closeMinute = 23 * 60))
            repo.saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = false, useSchedule = false))
        }
        val activity = launchAdega()
        activity.shows("Horário de funcionamento")
        activity.click("Horário de funcionamento")
        activity.shows("Seguir horário")

        activity.click("Seguir horário")
        val on = awaitDb({ repo.settings() }, { it.useSchedule })
        assertTrue("seguindo o horário, a loja abre nos turnos", on.useSchedule && on.isOpen)

        activity.awaitEnabled("Seguir horário")
        activity.click("Seguir horário")
        val off = awaitDb({ repo.settings() }, { !it.useSchedule })
        assertFalse("só quis ver como era: a loja fechada continua fechada", off.useSchedule || off.isOpen)
    }

    @Test
    fun `a store closed for vacation stays closed when the schedule is turned off and on again or a shift is saved`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveHours(StoreHours(id = "h-sexta", dayOfWeek = 5, openMinute = 17 * 60, closeMinute = 23 * 60))
            repo.saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = false, useSchedule = true))
        }
        val activity = launchAdega()
        activity.shows("Horário de funcionamento")
        activity.click("Horário de funcionamento")
        activity.shows("Seguir horário")

        activity.click("Seguir horário")
        assertFalse(awaitDb({ repo.settings() }, { !it.useSchedule }).isOpen)
        activity.awaitEnabled("Seguir horário")
        activity.click("Seguir horário")
        assertFalse(awaitDb({ repo.settings() }, { it.useSchedule }).isOpen)

        activity.awaitEnabled("Sexta")
        activity.click("Sexta")
        activity.shows("Editar turno")
        activity.click("18")
        activity.click("Salvar")
        val saved = awaitDb({ repo.hours() }, { it.single().openMinute == 18 * 60 })
        assertEquals(18 * 60, saved.single().openMinute)
        assertFalse(runBlocking { repo.settings() }.isOpen)
    }

    /** Sexta, das 18:00 às 02:00 de sábado. */
    private val fridayNight = StoreHours(id = "h-sexta", dayOfWeek = 5, openMinute = 18 * 60, closeMinute = 2 * 60)

    /** Abre a folha de horário com a loja aberta e seguindo o horário, às [hour]:[minute] do dia [day] de dezembro em [zone]. */
    private fun openScheduleSheetAt(
        day: Int,
        hour: Int,
        minute: Int,
        shifts: List<StoreHours> = listOf(fridayNight),
        zone: String = "America/Sao_Paulo",
        isOpen: Boolean = true,
    ): ShellTestActivity {
        val now = LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
        pedidosNowEpochMs = { now }
        runBlocking {
            val repo = RoomStoreRepository(db)
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = zone))
            shifts.forEach { repo.saveHours(it) }
            repo.saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = isOpen, useSchedule = true))
        }
        val activity = launchAdega()
        activity.shows("Horário de funcionamento")
        activity.click("Horário de funcionamento")
        activity.shows("Seguir horário")
        return activity
    }

    private fun ShellTestActivity.turnScheduleOff(): StoreSettings {
        click("Seguir horário")
        return awaitDb({ RoomStoreRepository(db).settings() }, { !it.useSchedule }).also { assertFalse(it.useSchedule) }
    }

    @After
    fun restoreClock() {
        pedidosNowEpochMs = System::currentTimeMillis
        rapidTapClock = SystemClock::uptimeMillis
    }

    @Test
    fun `turning the schedule off outside the shift does not open the store, and turning it back on keeps it open in the shifts`() {
        val activity = openScheduleSheetAt(day = 19, hour = 3, minute = 0)
        assertFalse("às 3h ninguém abriu a loja", activity.turnScheduleOff().isOpen)

        activity.awaitEnabled("Seguir horário")
        activity.click("Seguir horário")
        val back = awaitDb({ RoomStoreRepository(db).settings() }, { it.useSchedule })
        assertTrue("voltar a chave desfaz o toque", back.useSchedule && back.isOpen)
    }

    @Test
    fun `turning the schedule off inside the shift keeps the store as it is, even after midnight`() {
        assertTrue(openScheduleSheetAt(day = 19, hour = 1, minute = 30).turnScheduleOff().isOpen)
    }

    @Test
    fun `turning the schedule off inside the shift keeps a store closed by hand closed`() {
        assertFalse(openScheduleSheetAt(day = 18, hour = 20, minute = 0, isOpen = false).turnScheduleOff().isOpen)
    }

    @Test
    fun `turning the schedule off with no shift registered keeps the store open`() {
        assertTrue(openScheduleSheetAt(day = 19, hour = 3, minute = 0, shifts = emptyList()).turnScheduleOff().isOpen)
    }

    @Test
    fun `turning the schedule off uses the store time zone, not the one of the phone`() {
        val phone = TimeZone.getDefault()
        try {
            // 17:30 em Manaus (a loja, ainda fechada) são 18:30 em São Paulo (o celular, já dentro do turno).
            TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
            assertFalse(openScheduleSheetAt(day = 18, hour = 17, minute = 30, zone = "America/Manaus").turnScheduleOff().isOpen)
        } finally {
            TimeZone.setDefault(phone)
        }
    }

    @Test
    fun `new shift without chosen hours shows error and does not save`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Horário de funcionamento")

        activity.click("Horário de funcionamento")
        activity.click("+ Turno")
        activity.shows("Novo turno", "--:--")

        activity.click("Salvar")
        activity.shows("Escolha o horário de abrir e o de fechar.")
        assertTrue(runBlocking { repo.hours() }.isEmpty())
    }

    @Test
    fun `shift picker applies selected minutes to opening time`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Horário de funcionamento")

        activity.click("Horário de funcionamento")
        activity.click("+ Turno")
        activity.shows("Novo turno", "Hora de abrir")

        activity.click("10")
        // Em turno novo, escolher a hora de abrir avança para FECHA; voltamos para ABRE para ajustar os minutos.
        activity.click("ABRE")
        activity.shows("Hora de abrir")
        activity.click(":30")
        activity.shows("10:30")
        activity.click("FECHA")
        activity.click("18")
        activity.click("Salvar")

        val hours = awaitDb({ repo.hours() }, { it.size == 1 })
        val shift = hours.single()
        assertEquals(630, shift.openMinute)
        assertEquals(1080, shift.closeMinute)
    }

    @Test
    fun `editing legacy shift with non-quarter minute keeps minute selected and preserves value`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveHours(
                StoreHours(
                    id = "h-legacy",
                    dayOfWeek = 5,
                    openMinute = 17 * 60 + 20,
                    closeMinute = 2 * 60,
                ),
            )
        }

        val activity = launchAdega()
        activity.shows("Horário de funcionamento")

        activity.click("Horário de funcionamento")
        activity.shows("Sexta", "17:20 às 02:00")
        activity.click("Sexta")

        activity.shows("Editar turno", "17:20", ":20")
        assertTrue(activity.isSelected(":20"))
        assertTrue(activity.isSelected("17"))
        activity.click("Salvar")

        activity.shows("Seguir horário", "17:20 às 02:00")
        val saved = runBlocking { repo.hours() }.single()
        assertEquals("h-legacy", saved.id)
        assertEquals(5, saved.dayOfWeek)
        assertEquals(1040, saved.openMinute)
        assertEquals(120, saved.closeMinute)
    }

    @Test
    fun `clearing pix key turns pix first off and invalid min order is refused`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    acceptPix = true,
                    pixKey = "adega@exemplo.com",
                    newNumberPixFirst = true,
                    minOrderCents = 2500L,
                ),
            )
        }

        val activity = launchAdega()
        activity.shows("R$ 25", "Pix com a chave da loja")

        activity.click("Pix com a chave da loja")
        activity.shows("Chave Pix", "Salvar")
        activity.setText("Chave Pix", "")
        activity.click("Salvar")

        activity.shows("Cliente novo paga Pix antes foi desligado: sem Pix não dá para exigir.")
        val afterClear = awaitDb({ repo.settings() }, { it.pixKey.isEmpty() && !it.newNumberPixFirst })
        assertEquals("", afterClear.pixKey)
        assertFalse(afterClear.acceptPix)
        assertFalse(afterClear.newNumberPixFirst)

        activity.awaitEnabled("Pedido mínimo")
        activity.click("Pedido mínimo")
        activity.shows("Valor mínimo", "Salvar")
        activity.setText("Valor mínimo", "abc")
        activity.click("Salvar")
        activity.shows("Valor inválido. Ex.: 7,00")
        assertEquals(2500L, runBlocking { repo.settings().minOrderCents })

        activity.setText("Valor mínimo", "30,50")
        activity.click("Salvar")
        val afterMin = awaitDb({ repo.settings() }, { it.minOrderCents == 3050L })
        assertEquals(3050L, afterMin.minOrderCents)
        activity.shows("R$ 30,50")
    }

    @Test
    fun `schedule on without shifts warns the store looks closed`() {
        val repo = RoomStoreRepository(db)
        runBlocking { repo.saveSettings(StoreSettings(useSchedule = true)) }

        val activity = launchAdega()
        activity.shows("Fechada · sem turnos")
        activity.click("Horário de funcionamento")
        activity.shows("Sem turnos cadastrados: o robô vai dizer que a adega está fechada o tempo todo.")
    }

    @Test
    fun `alcohol cutoff saves stop as end and resume as start`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Parar álcool a partir de")

        activity.click("Parar álcool a partir de")
        activity.shows("Parar venda de álcool neste horário", "PARA ÀS", "VOLTA ÀS")
        if (activity.toggleState("Parar venda de álcool neste horário") != ToggleableState.On) {
            activity.click("Parar venda de álcool neste horário")
        }
        activity.shows("Hora de parar")
        activity.click("22")
        activity.click("VOLTA ÀS")
        activity.shows("Hora de voltar")
        activity.click("09")
        activity.shows("dia seguinte")
        activity.click("Salvar")

        val saved = awaitDb({ repo.settings() }, { it.alcoholCutoffEnabled })
        assertTrue(saved.alcoholCutoffEnabled)
        // Vende de 09:00 (início, incluso) até 22:00 (fim, excluso): parar = fim, voltar = início.
        // 09:00 e não 08:00: 480 é o padrão e não provaria que o campo "Voltar" foi gravado.
        assertEquals(540, saved.alcoholStartMinute)
        assertEquals(1320, saved.alcoholEndMinute)
    }

    @Test
    fun `neighborhood fee is saved in cents and garbage is refused`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Bairros e taxas")

        activity.click("Bairros e taxas")
        activity.click("+ Bairro")
        activity.shows("Novo bairro", "Nome do bairro", "Taxa de entrega")
        activity.setText("Nome do bairro", "Centro")
        activity.setText("Taxa de entrega", "abc")
        activity.click("Salvar")
        activity.shows("Valor inválido. Ex.: 7,00")
        assertTrue(runBlocking { repo.neighborhoods() }.isEmpty())

        activity.setText("Taxa de entrega", "7,50")
        activity.click("Salvar")
        val saved = awaitDb({ repo.neighborhoods() }, { it.size == 1 })
        assertEquals("Centro", saved.single().name)
        assertEquals(750L, saved.single().deliveryFeeCents)
    }

    @Test
    fun `pickup has its own switch and never shows up among the neighborhoods`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.shows("Retirada na loja", "Desligada. Ligue se o cliente pode vir buscar")
        activity.clickByContentDescription("Aceitar retirada na loja")
        val created = awaitDb({ repo.neighborhoods() }, { it.size == 1 }).single()
        assertEquals(Neighborhood(created.id, "Retirar na loja", 0L, sortOrder = 1, isPickup = true), created)
        activity.shows("Ligada: o cliente pede pelo robô e vem buscar, sem taxa", "Nenhum bairro")

        activity.click("Bairros e taxas")
        activity.shows("Nenhum bairro cadastrado ainda.")
        activity.doesNotShow("Retirar na loja")
        activity.click("+ Bairro")
        activity.setText("Nome do bairro", "Retirada na loja")
        activity.click("Salvar")
        activity.shows(PICKUP_HAS_OWN_SWITCH)
        assertEquals(1, runBlocking { repo.neighborhoods() }.size)
    }

    @Test
    fun `pickup sheet turns it off and on and changes the name the customer reads`() {
        val repo = RoomStoreRepository(db)
        runBlocking { repo.setPickup(true) }
        val activity = launchAdega()
        activity.click("Retirada na loja")
        activity.shows("Aceitar retirada", "Ligada: o robô oferece ao cliente.", "Toque para mudar o nome que o cliente vê")
        activity.doesNotShow("Taxa para o resto da cidade")
        activity.click("Aceitar retirada")
        awaitDb({ repo.neighborhoods() }, { !it.single().active })
        activity.shows("Desligada: o robô não oferece.")
        activity.click("Aceitar retirada")
        awaitDb({ repo.neighborhoods() }, { it.single().active })

        activity.click("Retirar na loja")
        activity.shows("Lugar de retirada", "Oferecer este lugar")
        activity.doesNotShow("Taxa de entrega")
        activity.setText("Nome que o cliente vê", "Retirar na loja (Rua 7)")
        activity.click("Salvar")
        val saved = awaitDb({ repo.neighborhoods() }, { it.single().name == "Retirar na loja (Rua 7)" }).single()
        assertTrue(saved.isPickup)
    }

    /** Cadastro de antes da marca: nada muda sozinho; a tela conta o que acontece e a chave resolve sem duplicar. */
    @Test
    fun `an old pickup neighborhood stays as it was until the owner turns the switch on`() {
        val repo = RoomStoreRepository(db)
        val old = Neighborhood("b-ret", "Retirar na loja", 0L, sortOrder = 4)
        runBlocking { repo.saveNeighborhood(old) }
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val activity = launchAdega()
        activity.shows("\"Retirar na loja\" está entre os bairros, e o robô ainda pede endereço. Ligue aqui para o cliente só vir buscar, sem taxa")
        assertEquals(listOf(old), runBlocking { repo.neighborhoods() })
        activity.click("Bairros e taxas")
        activity.shows("Grátis · o robô ainda pede endereço")
        activity.click("Fechar")
        activity.clickByContentDescription("Aceitar retirada na loja")
        assertEquals("o segundo toque ao fechar a folha não liga a chave", listOf(old), runBlocking { repo.neighborhoods() })
        tapAt += RAPID_TAP_MS
        activity.clickByContentDescription("Aceitar retirada na loja")
        assertEquals(listOf(old.copy(isPickup = true)), awaitDb({ repo.neighborhoods() }, { it.single().isPickup }))
    }

    @Test
    fun `delivery time with minimum above maximum is refused`() {
        val repo = RoomStoreRepository(db)
        val before = runBlocking { repo.settings() }
        val activity = launchAdega()
        activity.shows("Tempo de entrega")

        activity.click("Tempo de entrega")
        activity.setText("Mínimo (minutos)", "50")
        activity.setText("Máximo (minutos)", "40")
        activity.click("Salvar")
        activity.shows("O máximo precisa ser maior ou igual ao mínimo.")
        val after = runBlocking { repo.settings() }
        assertEquals(before.estimatedDeliveryMinMinutes, after.estimatedDeliveryMinMinutes)
        assertEquals(before.estimatedDeliveryMaxMinutes, after.estimatedDeliveryMaxMinutes)
    }

    @Test
    fun `unregistered store warning shows without store or name and disappears after saving`() {
        val warning = "Cadastre a loja para o robô começar a responder"
        val repo = RoomStoreRepository(db)

        // 1) Banco vazio (sem linha em store_settings): aviso aparece.
        val activity = launchAdega()
        activity.shows(warning, "Nome da adega")

        // 2) Linha gravada sem nome (ex.: chave "aberta") ou só com espaços: aviso continua visível.
        runBlocking { repo.setOpen(true) }
        settle()
        activity.shows(warning)

        runBlocking { repo.saveSettings(StoreSettings(storeName = "   ", isOpen = true)) }
        settle()
        activity.shows(warning)

        // 3) O próprio aviso abre a folha do nome; salvo o nome, ele some.
        activity.click(warning)
        activity.shows("Salvar")
        activity.setText("Nome da adega", "Adega da Praça")
        activity.click("Salvar")

        val saved = awaitDb({ repo.settings() }, { it.storeName == "Adega da Praça" })
        assertEquals("Adega da Praça", saved.storeName)
        activity.shows("ADEGA DA PRAÇA")
        activity.doesNotShow(warning)
    }

    @Test
    fun `typing a foreign phone warns before saving and still allows saving`() {
        val repo = RoomStoreRepository(db)
        val activity = launchAdega()
        activity.click("Pix com a chave da loja")
        activity.shows("Chave Pix", "Salvar")

        activity.setText("Chave Pix", "+1 (555) 123-4567")
        activity.setText("Nome do titular", "José da Silva")

        // Antes de salvar: avisa claramente que vai como telefone de outro país, nunca como "Celular".
        activity.shows(
            "Vai como telefone de outro país: +15551234567. " +
                "Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234.",
        )
        activity.doesNotShow("Celular: +15551234567")

        activity.click("Salvar")
        val saved = awaitDb({ repo.settings() }, { it.pixKey == "+15551234567" })
        assertEquals("+15551234567", saved.pixKey)
        assertEquals("José da Silva", saved.pixHolderName)
        assertTrue(saved.acceptPix)
    }

    @Test
    fun `restored saved pix keys with outer spaces still trigger warnings on row, sheet and switch`() {
        val repo = RoomStoreRepository(db)

        // 1) Possível falta do 55 com espaços nas pontas: avisa na linha, avisa na folha e ainda permite salvar.
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = true, pixKey = " +34999991234 ")) }
        val missing55 = launchAdega()
        missing55.shows("Confira a chave Pix: pode estar faltando o 55. Toque aqui.")
        missing55.click("Pix com a chave da loja")
        missing55.shows(
            "Confira a chave Pix: pode estar faltando o 55. Hoje ela é +34999991234, um telefone de outro país. " +
                "Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234.",
        )
        missing55.setText("Nome do titular", "Maria da Silva")
        missing55.click("Salvar")
        val kept = awaitDb({ repo.settings() }, { it.pixHolderName == "Maria da Silva" })
        assertEquals("+34999991234", kept.pixKey)

        // 2) Telefone +55 impagável com espaços nas pontas: avisa na linha, na folha e recusa re-salvar.
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = true, pixKey = " +553478121234 ")) }
        val unpayable = relaunch(AppNavigationState().navigate(Destination.Tab(MainTab.ADEGA)))
        unpayable.shows("Este telefone não recebe Pix. Toque aqui para trocar a chave.")
        unpayable.click("Pix com a chave da loja")
        unpayable.shows("Chave Pix inválida.")
        unpayable.setText("Nome do titular", "José da Silva")
        unpayable.click("Salvar")
        Thread.sleep(200)
        settle()
        assertEquals("", runBlocking { repo.settings().pixHolderName })

        // 3) Telefone fixo com espaços nas pontas e Pix desligado: ligar pela chave pede outra chave.
        runBlocking { repo.saveSettings(StoreSettings(acceptPix = false, pixKey = " +553432101234 ")) }
        val landline = relaunch(AppNavigationState().navigate(Destination.Tab(MainTab.ADEGA)))
        landline.shows("Pix com a chave da loja")
        landline.clickByContentDescription("Ativar Pix com a chave da loja")
        Thread.sleep(200)
        settle()
        assertFalse(runBlocking { repo.settings().acceptPix })
        landline.shows(landlineNotice)
    }

    @Test
    fun `saving a settings sheet ignores an immediate tap on a switch underneath`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    storeName = "Adega do Zé",
                    acceptPix = true,
                    pixKey = "adega@exemplo.com",
                    newNumberPixFirst = false,
                ),
            )
        }

        val activity = launchAdega()
        activity.shows("Nome da adega", "Cliente novo paga Pix antes")

        activity.click("Nome da adega")
        activity.shows("Salvar")
        activity.setText("Nome da adega", "Adega da Praça")
        activity.click("Salvar")
        awaitDb({ repo.settings() }, { it.storeName == "Adega da Praça" })
        var tries = 0
        while (texts(activity).any { it == "Salvar" } && tries++ < 40) {
            Thread.sleep(25)
            settle()
        }
        activity.awaitEnabled("Cliente novo paga Pix antes")

        tapAt += 200L
        activity.click("Cliente novo paga Pix antes")
        repeat(10) {
            Thread.sleep(30)
            settle()
        }
        assertFalse(
            "segundo toque após Salvar não pode ligar a chave atrás da folha",
            runBlocking { repo.settings().newNumberPixFirst },
        )
        assertEquals(ToggleableState.Off, activity.toggleState("Cliente novo paga Pix antes"))

        tapAt += 500L
        activity.click("Cliente novo paga Pix antes")
        val saved = awaitDb({ repo.settings() }, { it.newNumberPixFirst })
        assertTrue("um toque de verdade liga a chave", saved.newNumberPixFirst)
        assertEquals(ToggleableState.On, activity.toggleState("Cliente novo paga Pix antes"))
    }
}

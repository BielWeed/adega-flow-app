package com.barberflow.app.clientesconversas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.clientes.hasSearchTextLetter
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatosListaTela
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.QualNumeroSheet
import com.barberflow.app.contatos.rememberContatosListaEstado
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ClientesTela
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.ui.ClientesHarness
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberColorScheme
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Cobertura consolidada da frente W2-F3 (`adega-053-ui-clientes-contatos`):
 * - `hasSearchTextLetter` em `ClientesModelo`, `ClienteLinha` e `ClienteDetalheSheet`;
 * - `AvisoDesfazer` (`expirado`, `reabilitarDesfazer` e `Dispatchers.Main.immediate`);
 * - `clearAndSetSemantics` no avatar de `ClienteLinha`, em `ClientesFiltros` e em `ContatosListaTela`;
 * - bordas WCAG `outline` vs `outlineVariant` (razao >= 3:1 sobre `surface`);
 * - empilhamento de `Seletor(larguraTotal = true)` em `320dp @ 2.0x` sem corte de palavra;
 * - guarda sincrona de 1 quadro (`executionState.busy` / `inFlight`) em `ClienteDetalheSheet`,
 *   `ClienteEditarSheet`, `RoboGeralCard` e `ClientesTela`.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ClientesContatosUi0453Test : ClientesHarness() {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val nowMs: Long = LocalDateTime.parse("2026-12-20T09:10:00").atZone(zone).toInstant().toEpochMilli()
    private lateinit var db: AppDatabase

    @Before
    fun setUpDb() {
        clientesNowEpochMs = { nowMs }
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        db.openHelper.writableDatabase
    }

    @After
    fun tearDownDb() {
        clientesNowEpochMs = System::currentTimeMillis
        fechaHarness()
        db.close()
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        fun linear(c: Float): Double {
            val d = c.toDouble()
            return if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        fun lum(c: Color): Double = 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
        val l1 = lum(fg)
        val l2 = lum(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun findUnmergedTexts(): List<String> =
        allUnmergedNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }

    private fun findTab(nome: String): SemanticsNode =
        allNodes().firstOrNull {
            it.role() == Role.Tab &&
                it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    .any { d -> d == nome || d.startsWith("$nome, ") }
        } ?: error("aba '$nome' nao encontrada; descricoes: ${descriptions()}")

    // ---- 1. hasSearchTextLetter em ClientesModelo, ClienteDetalheSheet e ClienteLinha ----

    @Test
    fun `hasSearchTextLetter ignores Lo fillers and recognizes supplementary letters`() {
        val fillers = "\u115F\u1160\u3164\uFFA0"
        val suppLetter = String(Character.toChars(0x10400))
        assertFalse(hasSearchTextLetter(fillers))
        assertFalse(hasSearchTextLetter("1234$fillers"))
        assertTrue(hasSearchTextLetter("a"))
        assertTrue(hasSearchTextLetter("$fillers$suppLetter"))
    }

    @Test
    fun `ClientesModelo montar treats query with Lo fillers as phone digit search and orders bloqueados`() {
        val fillers = "\u115F\u1160\u3164\uFFA0"
        val suppLetter = String(Character.toChars(0x10400))
        val cliTelefone = ClientEntity("c-tel", "Maria Souza", "(34) 99811-2020", null, true)
        val cliFillerBloq = ClientEntity("c-fill", "$fillers 5534990001111", "34990001111", null, true)
        val cliSuppBloq = ClientEntity("c-supp", "${suppLetter}na", "34990002222", null, true)
        val bindFiller = MessagingBindingEntity(
            conversationId = "wa:fill",
            displayLabel = cliFillerBloq.name,
            clientId = cliFillerBloq.id,
            paused = false,
            lastSeenAt = nowMs - 10_000L,
            blocked = true,
        )
        val bindSupp = MessagingBindingEntity(
            conversationId = "wa:supp",
            displayLabel = cliSuppBloq.name,
            clientId = cliSuppBloq.id,
            paused = false,
            lastSeenAt = nowMs - 20_000L,
            blocked = true,
        )
        val bindReal = MessagingBindingEntity(
            conversationId = "wa:tel-bloq",
            displayLabel = "$fillers 9999",
            clientId = null,
            paused = false,
            lastSeenAt = nowMs - 30_000L,
            blocked = true,
        )

        val base = prepararIndiceClientes(
            clients = listOf(cliTelefone, cliFillerBloq, cliSuppBloq),
            bindings = listOf(bindFiller, bindSupp, bindReal),
            sessions = emptyList(),
            zone = zone,
            erro = false,
            conversasLidas = true,
        ).paraInstante(nowMs)

        // Busca com digitos + filler Lo continua sendo busca telefonica (acha Maria Souza por 998112020).
        val porDigitos = base.montar(FiltroClientes.TODOS, "${fillers}99811-2020")
        assertTrue(porDigitos.linhas.any { it.clientId == cliTelefone.id })

        // Controle negativo: letra real desativa busca por digitos.
        val comLetra = base.montar(FiltroClientes.TODOS, "a998112020")
        assertTrue(comLetra.linhas.isEmpty())

        // Em BLOQUEADOS, letra suplementar vem antes de nomes apenas com filler/digitos.
        val bloqueados = base.montar(FiltroClientes.BLOQUEADOS, "")
        val idxSupp = bloqueados.linhas.indexOfFirst { it.clientId == cliSuppBloq.id }
        val idxFiller = bloqueados.linhas.indexOfFirst { it.clientId == cliFillerBloq.id }
        val idxSemCad = bloqueados.linhas.indexOfFirst { it.chave == "w:wa:tel-bloq" }
        assertTrue("letra suplementar deve vir antes de filler+numero: ${bloqueados.linhas.map { it.nome }}", idxSupp in 0 until idxFiller)
        assertTrue("contato sem cadastro com filler+numero fica no grupo sem letra", idxSemCad > idxSupp)
    }

    @Test
    fun `primeiroNomeDe preserves phone number containing Lo filler and splits real names`() {
        val filler = "\u3164"
        val suppLetter = String(Character.toChars(0x10400))
        val phoneWithFiller = "$filler+55 34 99877-1203"
        assertEquals(phoneWithFiller, primeiroNomeDe(phoneWithFiller))
        assertEquals("Bruno", primeiroNomeDe("Bruno Lima"))
        assertEquals(suppLetter, primeiroNomeDe("$suppLetter Silva"))
    }

    @Test
    fun `ClienteLinha treats phone with Lo filler as phone and drops date without cutting`() {
        val filler = "\u3164"
        val phoneNome = "$filler+55 34 99877-1203"
        val linha = ClienteLinhaModelo(
            chave = "w:wa:filler",
            clientId = null,
            conversationIds = listOf("wa:filler"),
            nome = phoneNome,
            naoECliente = true,
            bloqueado = false,
            marcador = false,
            estado = ConversaEstado.RoboResponde,
            iniciais = "AS",
            segundaLinha = "Escreveu há 5 min",
            icone = null,
            terceiraLinha = null,
            data = "09:05",
            dataDeHoje = false,
        )
        mostrar {
            Box(Modifier.padding(horizontal = 24.dp).fillMaxWidth()) {
                ClienteLinha(linha = linha, onClick = {})
            }
        }
        // Avatar clearAndSetSemantics: iniciais fora da arvore mesclada, presentes na unmerged.
        naoMostra("AS")
        assertTrue("AS" in findUnmergedTexts())
        // Telefone inteiro (nao truncado) com filler Lo: data desce para linha propria em 1.0x.
        val nomeBounds = textoSolto(phoneNome).boundsInRoot
        val dataBounds = textoSolto("09:05").boundsInRoot
        assertTrue("data deve descer para nao cortar telefone com filler Lo", dataBounds.top >= nomeBounds.bottom - 1f)
    }

    // ---- 2. AvisoDesfazer: expirado, reabilitarDesfazer e Main.immediate ----

    @Test
    fun `AvisoDesfazer blocks tap after expiry even if reabilitarDesfazer increments`() {
        val gate = CompletableDeferred<Unit>()
        var desfez = 0
        var sumiu = 0
        var reabilitar by mutableStateOf(0)
        mostrar {
            FabOuAvisoDesfazer(
                aviso = "Bruno bloqueado.",
                avisoId = 1,
                ocupado = false,
                reabilitarDesfazer = reabilitar,
                esperar = { gate.await() },
                onDesfazer = { desfez++ },
                onSumir = { sumiu++ },
                fab = { Text("FAB") },
            )
        }
        // Reabilitacao antes de vencer funciona.
        clicar(ClientesTextos.DESFAZER)
        assertEquals(1, desfez)
        reabilitar++
        settle()
        // Agora vence o tempo (sem remover aviso de fora) e tenta reabilitar.
        gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        settle()
        assertEquals(1, sumiu)
        reabilitar++
        settle()
        val botao = clickableWithText(ClientesTextos.DESFAZER)
        assertFalse("Desfazer vencido deve permanecer desabilitado", botao.isEnabled())
        botao.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals("Desfazer vencido nao pode disparar onDesfazer", 1, desfez)
    }

    @Test
    fun `AvisoDesfazer default delay advances with Main immediate`() {
        var sumiu = 0
        mostrar {
            FabOuAvisoDesfazer(
                aviso = "Bruno bloqueado.",
                avisoId = 2,
                ocupado = false,
                onDesfazer = {},
                onSumir = { sumiu++ },
                fab = { Text("FAB") },
            )
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AVISO_DESFAZER_MS + 100L))
        settle()
        assertEquals(1, sumiu)
    }

    // ---- 3. clearAndSetSemantics em ClientesFiltros e ContatosListaTela ----

    @Test
    fun `ClientesFiltros hides inner text from merged tree while preserving tab semantics`() {
        mostrar {
            ClientesFiltros(
                filtro = FiltroClientes.COM_VOCE,
                comVoce = 4,
                bloqueados = 2,
                onFiltro = {},
                modifier = Modifier.fillMaxWidth(),
            )
        }
        naoMostra("Todos", "Com você", "4", "Bloqueados", "2")
        val unmerged = findUnmergedTexts()
        assertTrue(unmerged.containsAll(listOf("Todos", "Com você", "4", "Bloqueados", "2")))
        assertEquals(true, findTab("Com você").config.getOrNull(SemanticsProperties.Selected))
        assertTrue("Com você, 4" in descriptions())
    }

    @Test
    fun `ContatosListaTela hides filter and selector duplicate text from merged tree`() {
        val contato = ContatoCelular(1L, "k1", "Carlos Mendes", listOf(NumeroContato("(34) 99321-4455", null, 2, null)))
        mostrar {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(listOf(contato), false),
                clientes = emptyList(),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
            )
        }
        naoMostra("Todos", "Já conversaram", "Escolhidos", "Cliente", "Bloquear")
        val unmerged = findUnmergedTexts()
        assertTrue(unmerged.containsAll(listOf("Todos", "Já conversaram", "Escolhidos", "Cliente", "Bloquear")))
        assertTrue("Cliente, Carlos Mendes" in descriptions())
        assertTrue("Bloquear, Carlos Mendes" in descriptions())
    }

    // ---- 4. WCAG outline >= 3:1 e borda de OpcaoDeNumero ----

    @Test
    fun `theme outline meets WCAG 1_4_11 contrast and QualNumeroSheet renders outline border when unselected`() {
        val ratio = contrastRatio(BarberColorScheme.outline, BarberColorScheme.surface)
        assertTrue("outline (#8E877D) sobre surface deve ter >= 3.0:1; veio $ratio", ratio >= 3.0)

        val contato = ContatoCelular(
            1L,
            "k-num",
            "Paulo Freitas",
            listOf(
                NumeroContato("(34) 99811-2020", null, 2, null),
                NumeroContato("(34) 3232-1100", null, 1, null),
            ),
        )
        mostrar {
            QualNumeroSheet(
                contato = contato,
                onUsar = {},
                onCancelar = {},
            )
        }
        val secondOption = allNodes().first {
            it.role() == Role.RadioButton && it.config.getOrNull(SemanticsProperties.Selected) == false
        }
        val decorView = ShadowDialog.getShownDialogs().last { it.isShowing }.window!!.decorView
        val bmp = Bitmap.createBitmap(decorView.width, decorView.height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(AndroidColor.WHITE)
            decorView.draw(this)
        }
        val b = secondOption.boundsInRoot
        val x = b.center.x.toInt().coerceIn(0, bmp.width - 1)
        val yTop = b.top.toInt().coerceIn(0, bmp.height - 1)
        val expected = BarberColorScheme.outline.toArgb()
        val sampleBand = (0..3).map { dy -> bmp.getPixel(x, (yTop + dy).coerceIn(0, bmp.height - 1)) }
        assertTrue(
            "borda superior da opcao nao selecionada deve usar cores.outline ($expected); pixels: $sampleBand",
            sampleBand.any { it == expected },
        )
    }

    // ---- 5. ContatosListaTela empilhado em 320dp @ 2.0x ----

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
    fun `ContatosListaTela stacks selector vertically at 2_0x on 320dp without clipping`() {
        val contato = ContatoCelular(1L, "k1", "Carlos Mendes", listOf(NumeroContato("(34) 99321-4455", null, 2, null)))
        mostrar(fontScale = 2.0f) {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(listOf(contato), false),
                clientes = emptyList(),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
            )
        }
        val cliente = nodeWithDescription("Cliente, Carlos Mendes").boundsInRoot
        val bloquear = nodeWithDescription("Bloquear, Carlos Mendes").boundsInRoot
        assertTrue("em 320dp @ 2.0x Bloquear ($bloquear) deve ficar abaixo de Cliente ($cliente)", bloquear.top >= cliente.bottom - 1f)
        assertTrue("Cliente deve ter >= 48dp", cliente.height / density >= 47.5f)
        assertTrue("Bloquear deve ter >= 48dp", bloquear.height / density >= 47.5f)
        confereInteiro(textoSolto("Cliente"), "320dp 2.0x")
        confereInteiro(textoSolto("Bloquear"), "320dp 2.0x")
    }

    // ---- 6. Guarda sincrona de 1 quadro (executionState.busy / inFlight) ----

    @Test
    fun `RoboGeralCard blocks actions on inFlight before recomposition and disables on executionState busy`() {
        val exec = OperationalExecutionState()
        var ligou = 0
        var desligou = 0
        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides exec) {
                RoboGeralCard(
                    estado = RoboGeralEstado.Ligado(atendendoAgora = 2),
                    onLigar = { ligou++ },
                    onDesligar = { desligou++ },
                    onResolver = {},
                    busy = false,
                )
            }
        }
        val sw = allNodes().first { it.config.contains(SemanticsProperties.ToggleableState) }
        exec.inFlight.set(true)
        sw.config[SemanticsActions.OnClick].action?.invoke()
        settle()
        naoMostra(ClientesTextos.DESLIGAR_TITULO)
        assertEquals(0, desligou)
        assertEquals(0, ligou)

        exec.inFlight.set(false)
        exec.onBusyChange(true)
        settle()
        val swBusy = allNodes().first { it.config.contains(SemanticsProperties.ToggleableState) }
        assertFalse("switch deve desabilitar quando executionState.busy = true", swBusy.isEnabled())
    }

    @Test
    fun `ClienteDetalheSheet blocks actions on inFlight and disables on executionState busy`() {
        val exec = OperationalExecutionState()
        val cli = ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344", null, true)
        val bind = MessagingBindingEntity(
            conversationId = "wa:bruno",
            displayLabel = "Bruno Lima",
            clientId = cli.id,
            paused = false,
            lastSeenAt = nowMs - 60_000L,
        )
        val detalhe = ClienteDetalheModelo(
            clientId = cli.id,
            nome = cli.name,
            subtitulos = listOf("(34) 99702-3344 · Cadastrado por você"),
            podeEditar = true,
            status = StatusDetalhe(null, PontoStatus.VERDE, "Robô respondendo", "Responde normalmente.", null),
            devolverConversaId = null,
            bloquearConversaIds = listOf(bind.conversationId),
            desbloquearConversaIds = emptyList(),
            desbloquearPedeConfirmacao = false,
            bloquearAntes = null,
            jaTenhoConversaId = null,
            dicaSemConversa = null,
            whatsapp = BlocoWhatsApp.Conversas(listOf(BlocoWhatsApp.Item(bind.conversationId, "Bruno Lima", false))),
        )
        var editou = 0
        var fechou = 0
        val acoes = ClientesAcoes(db)
        val bindings = ConversationBindings(db)
        val host = ScreenHost(busy = false, execute = {}, navigate = {})
        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides exec) {
                ClienteDetalheSheet(
                    detalhe = detalhe,
                    candidatos = listOf(cli),
                    acoes = acoes,
                    bindings = bindings,
                    host = host,
                    onFechar = { fechou++ },
                    onEditar = { editou++ },
                    onBloqueou = { _, _ -> },
                )
            }
        }
        exec.inFlight.set(true)
        clickableWithText(ClientesTextos.BOTAO_EDITAR).config[SemanticsActions.OnClick].action?.invoke()
        settle()
        assertEquals("inFlight deve bloquear onEditar antes da recomposicao", 0, editou)

        exec.inFlight.set(false)
        exec.onBusyChange(true)
        settle()
        assertFalse("Bloquear deve ficar desabilitado com executionState.busy", clickableWithText(ClientesTextos.BOTAO_BLOQUEAR).isEnabled())
        assertEquals(0, fechou)
    }

    @Test
    fun `ClienteEditarSheet blocks save and cancel on inFlight and disables on executionState busy`() {
        val exec = OperationalExecutionState()
        val cli = ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344", null, true)
        var executou = 0
        var fechou = 0
        val host = ScreenHost(busy = false, execute = { executou++ }, navigate = {})
        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides exec) {
                ClienteEditarSheet(
                    cliente = cli,
                    clientes = listOf(cli),
                    nomeNoWhatsApp = null,
                    conversasDoCliente = emptyList(),
                    remocao = PodeRemover.Pode,
                    zone = zone,
                    nomesDosBairros = emptyMap(),
                    db = db,
                    acoes = ClientesAcoes(db),
                    host = host,
                    onFechar = { fechou++ },
                    onUsarCliente = {},
                )
            }
        }
        exec.inFlight.set(true)
        clickableWithText(ClientesTextos.SALVAR_CLIENTE).config[SemanticsActions.OnClick].action?.invoke()
        clickableWithText(ClientesTextos.CANCELAR).config[SemanticsActions.OnClick].action?.invoke()
        settle()
        assertEquals("inFlight deve bloquear salvar", 0, executou)
        assertEquals("inFlight deve bloquear fechar/cancelar", 0, fechou)

        exec.inFlight.set(false)
        exec.onBusyChange(true)
        settle()
        assertFalse("Salvar deve desabilitar com executionState.busy", clickableWithText(ClientesTextos.SALVAR_CLIENTE).isEnabled())
        assertFalse("Cancelar deve desabilitar com executionState.busy", clickableWithText(ClientesTextos.CANCELAR).isEnabled())
    }

    @Test
    fun `ClientesTela blocks line tap on inFlight and disables controls on executionState busy`() {
        val exec = OperationalExecutionState()
        val cli = ClientEntity("c-andre", "André Souza", "(34) 99811-2020", null, true)
        val data = AppData(
            clients = listOf(cli),
            messagingBindings = emptyList(),
            botSettings = null,
            zone = zone,
        )
        val host = ScreenHost(busy = false, execute = {}, navigate = {})
        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides exec) {
                ClientesTela(
                    db = db,
                    data = data,
                    host = host,
                    robot = null,
                )
            }
        }
        exec.inFlight.set(true)
        clickableWithText("André Souza").config[SemanticsActions.OnClick].action?.invoke()
        settle()
        naoMostra(ClientesTextos.BOTAO_EDITAR)

        exec.inFlight.set(false)
        exec.onBusyChange(true)
        settle()
        assertFalse("Linha do cliente deve desabilitar com executionState.busy", clickableWithText("André Souza").isEnabled())
        assertFalse("Novo cliente deve desabilitar com executionState.busy", clickableWithText(ClientesTextos.BOTAO_NOVO_CLIENTE).isEnabled())
    }
}

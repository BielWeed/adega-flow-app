package com.barberflow.app.ui

import android.content.res.Configuration
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.view.Window
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.ui.AdegaStoreNameSheet
import com.barberflow.app.adega.ui.CategoryEditSheet
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.clientesconversas.ClienteEditarSheet
import com.barberflow.app.clientesconversas.EscolherClienteConteudo
import com.barberflow.app.clientesconversas.PodeRemover
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatosTextos
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.QualNumeroSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * Regressão das barras do sistema (status e navegação por gestos) nas `ModalBottomSheet`s em tema escuro
 * (`UI_MODE_NIGHT_YES`) e do respiro horizontal (`ladosLivres()`) em paisagem com recorte lateral.
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-night-xhdpi")
class SheetNavBars0449Test : ClientesSheetHarness() {

    private fun janelaDaFolhaAberta(): Window =
        ShadowDialog.getShownDialogs().last { it.isShowing }.window!!

    private fun conferirTemaEscuroAtivo() {
        assertEquals(
            "teste precisa rodar com tema escuro do sistema ativo (UI_MODE_NIGHT_YES)",
            Configuration.UI_MODE_NIGHT_YES,
            activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
        )
    }

    private fun conferirBarrasClaras(rotulo: String) {
        conferirTemaEscuroAtivo()
        val janela = janelaDaFolhaAberta()
        val controle = WindowCompat.getInsetsController(janela, janela.decorView)
        assertTrue(
            "[$rotulo] barra de navegação deve manter ícones escuros sobre folha clara mesmo em tema escuro",
            controle.isAppearanceLightNavigationBars,
        )
        assertTrue(
            "[$rotulo] barra de status deve manter ícones escuros sobre folha clara mesmo em tema escuro",
            controle.isAppearanceLightStatusBars,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertFalse(
                "[$rotulo] barra de navegação não deve aplicar contraste escuro forçado sobre folha clara",
                janela.isNavigationBarContrastEnforced,
            )
        }
    }

    private fun aplicarRecorteHorizontal(esquerdaDp: Int, direitaDp: Int) {
        val decor = janelaDaFolhaAberta().decorView
        val insets = WindowInsetsCompat.Builder()
            .setInsets(
                WindowInsetsCompat.Type.displayCutout(),
                Insets.of((esquerdaDp * density).toInt(), 0, (direitaDp * density).toInt(), 0),
            )
            .build()
        decor.dispatchApplyWindowInsets(insets.toWindowInsets()!!)
        settle()
    }

    private fun conferirLadosLivres(rotulo: String, titulo: String, botaoDireita: String) {
        val tituloAntes = textoSolto(titulo).boundsInRoot.left
        val botaoAntes = clickableWithText(botaoDireita).boundsInRoot.right
        aplicarRecorteHorizontal(esquerdaDp = 44, direitaDp = 28)
        val tituloDepois = textoSolto(titulo).boundsInRoot.left
        val botaoDepois = clickableWithText(botaoDireita).boundsInRoot.right
        assertEquals(
            "[$rotulo] conteúdo deve deslocar 44dp para longe do recorte esquerdo",
            tituloAntes + 44f * density,
            tituloDepois,
            2f,
        )
        assertEquals(
            "[$rotulo] conteúdo deve recuar 28dp para longe do recorte direito",
            botaoAntes - 28f * density,
            botaoDepois,
            2f,
        )
    }

    @Test
    fun `controle negativo - ModalBottomSheet sem topoLivreDaFolha em tema escuro deixa barras escuras`() {
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("ControleSemHelper")
                }
            }
        }

        conferirTemaEscuroAtivo()
        val janela = janelaDaFolhaAberta()
        val controle = WindowCompat.getInsetsController(janela, janela.decorView)
        assertFalse(
            "controle negativo: sem topoLivreDaFolha, o material3 deixa isAppearanceLightNavigationBars=false no tema escuro",
            controle.isAppearanceLightNavigationBars,
        )
        assertFalse(
            "controle negativo: sem topoLivreDaFolha, o material3 deixa isAppearanceLightStatusBars=false no tema escuro",
            controle.isAppearanceLightStatusBars,
        )
    }

    @Test
    fun `ModalBottomSheet com topoLivreDaFolha em tema escuro forca barras claras no SDK 34`() {
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("ComHelper")
                }
            }
        }

        conferirBarrasClaras("ModalBottomSheet SDK 34")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-night-xhdpi")
    fun `QualNumeroSheet em tema escuro mantem barras claras no SDK 35 e apos rotacao`() {
        mostrar {
            QualNumeroSheet(
                contato = ContatoCelular(
                    contactId = 1L,
                    chave = "k-1",
                    nome = "Maria",
                    numeros = listOf(
                        NumeroContato("(34) 99123-4567", null, Phone.TYPE_MOBILE, null),
                        NumeroContato("(34) 99123-4568", null, Phone.TYPE_WORK_MOBILE, null),
                    ),
                ),
                onUsar = {},
                onCancelar = {},
            )
        }

        conferirBarrasClaras("QualNumeroSheet SDK 35 antes da rotação")
        recriar()
        conferirBarrasClaras("QualNumeroSheet SDK 35 após rotação")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-land-night-xhdpi")
    fun `ClienteDetalheSheet mantem barras claras e respeita recorte horizontal em paisagem`() {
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

        conferirBarrasClaras("ClienteDetalheSheet")
        conferirLadosLivres("ClienteDetalheSheet", "Maria Silva", "Bloquear")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-land-night-xhdpi")
    fun `ClienteEditarSheet mantem barras claras e respeita recorte horizontal em paisagem`() {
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

        conferirBarrasClaras("ClienteEditarSheet")
        conferirLadosLivres("ClienteEditarSheet", "Editar cliente", "Salvar cliente")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-land-night-xhdpi")
    fun `QualNumeroSheet respeita recorte horizontal em paisagem`() {
        mostrar {
            QualNumeroSheet(
                contato = ContatoCelular(
                    contactId = 1L,
                    chave = "k-1",
                    nome = "Maria",
                    numeros = listOf(
                        NumeroContato("(34) 99123-4567", null, Phone.TYPE_MOBILE, null),
                        NumeroContato("(34) 99123-4568", null, Phone.TYPE_WORK_MOBILE, null),
                    ),
                ),
                onUsar = {},
                onCancelar = {},
            )
        }

        conferirBarrasClaras("QualNumeroSheet")
        conferirLadosLivres("QualNumeroSheet", ContatosTextos.QUAL_NUMERO_TITULO, ContatosTextos.USAR_ESTE_NUMERO)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-land-night-xhdpi")
    fun `AdegaStoreNameSheet e CategoryEditSheet mantem barras claras e respeitam recorte horizontal`() {
        mostrar {
            AdegaStoreNameSheet(
                settings = StoreSettings(storeName = "Adega Teste"),
                busy = false,
                onSaveSettings = { _, _, _, _ -> },
                onDismiss = {},
            )
        }

        conferirBarrasClaras("AdegaStoreNameSheet")
        conferirLadosLivres("AdegaStoreNameSheet", "Nome da adega", "Salvar")
        fechaHarness()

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

        conferirBarrasClaras("CategoryEditSheet")
        conferirLadosLivres("CategoryEditSheet", "Nova categoria", "Salvar categoria")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-land-night-xhdpi")
    fun `EscolherClienteConteudo em ModalBottomSheet respeita recorte horizontal em paisagem`() {
        val maria = cliente("Maria Silva", "(34) 99123-4567")
        mostrar {
            ModalBottomSheet(
                onDismissRequest = {},
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                EscolherClienteConteudo(
                    titulo = "É outro cliente",
                    candidatos = listOf(maria),
                    escolhido = maria.id,
                    ocupado = false,
                    erro = null,
                    onEscolher = {},
                    onVoltar = {},
                    onConfirmar = {},
                )
            }
        }

        conferirBarrasClaras("EscolherClienteConteudo")
        conferirLadosLivres("EscolherClienteConteudo", "É outro cliente", "Confirmar")
    }

    @Test
    fun `contrato - todas as ModalBottomSheet de main usam topoLivreDaFolha com composed e ForcarBarrasClarasDaFolha`() {
        val moduleDir = listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val fontes = File(moduleDir, "src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()

        val voltarDaFolha = fontes.first { it.name == "VoltarDaFolha.kt" }.readText().replace("\r\n", "\n")
        assertTrue(
            "topoLivreDaFolha() deve continuar usando composed { ... }",
            voltarDaFolha.contains("internal fun Modifier.topoLivreDaFolha(): Modifier = composed {"),
        )
        assertTrue(
            "topoLivreDaFolha() deve invocar ForcarBarrasClarasDaFolha()",
            voltarDaFolha.contains("ForcarBarrasClarasDaFolha()"),
        )
        assertTrue(
            "ForcarBarrasClarasDaFolha() deve desativar isNavigationBarContrastEnforced em API >= 29",
            voltarDaFolha.contains("janela.isNavigationBarContrastEnforced = false"),
        )
        val telaCheia = fontes.first { it.name == "TelaCheiaDialog.kt" }.readText().replace("\r\n", "\n")
        assertTrue(
            "ladosLivres() deve usar composed { ... }",
            telaCheia.contains("fun Modifier.ladosLivres(): Modifier = composed {"),
        )

        val chamadas = mutableListOf<String>()
        val semHelper = mutableListOf<String>()
        for (arquivo in fontes) {
            val texto = arquivo.readText()
            val argsList = extrairArgumentosDeChamadas(texto, "ModalBottomSheet")
            for ((linha, args) in argsList) {
                val local = "${arquivo.name}:$linha"
                chamadas += local
                if (!args.contains("topoLivreDaFolha()")) {
                    semHelper += local
                }
            }
        }

        assertTrue("esperava ao menos 9 chamadas a ModalBottomSheet em src/main; encontrou: $chamadas", chamadas.size >= 9)
        assertTrue("ModalBottomSheet sem topoLivreDaFolha() (ficaria com barra invisível no tema escuro): $semHelper", semHelper.isEmpty())

        val corrigirSheet = fontes.first { it.name == "CorrigirConversaSheet.kt" }.readText()
        assertTrue(
            "EscolherClienteConteudo em CorrigirConversaSheet.kt deve usar .ladosLivres()",
            corrigirSheet.contains(".ladosLivres()"),
        )
        val semLados = fontes
            .mapNotNull { arquivo ->
                val texto = arquivo.readText()
                val qtdFolhas = extrairArgumentosDeChamadas(texto, "ModalBottomSheet").size
                if (qtdFolhas == 0) {
                    null
                } else {
                    val qtdLados = Regex("""\.ladosLivres\(\)""").findAll(texto).count()
                    if (qtdLados < qtdFolhas) "${arquivo.name} (folhas=$qtdFolhas, ladosLivres=$qtdLados)" else null
                }
            }
        assertTrue(
            "ModalBottomSheet sem .ladosLivres() correspondente no arquivo: $semLados",
            semLados.isEmpty(),
        )
    }

    private fun extrairArgumentosDeChamadas(codigo: String, nomeFuncao: String): List<Pair<Int, String>> {
        val resultados = mutableListOf<Pair<Int, String>>()
        val n = codigo.length
        var i = 0
        var linha = 1
        while (i < n) {
            val c = codigo[i]
            if (c == '\n') {
                linha++
                i++
                continue
            }
            if (c == '/' && i + 1 < n && codigo[i + 1] == '/') {
                while (i < n && codigo[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < n && codigo[i + 1] == '*') {
                i += 2
                while (i + 1 < n && !(codigo[i] == '*' && codigo[i + 1] == '/')) {
                    if (codigo[i] == '\n') linha++
                    i++
                }
                i += 2
                continue
            }
            if (c == '"') {
                if (i + 2 < n && codigo[i + 1] == '"' && codigo[i + 2] == '"') {
                    i += 3
                    while (i + 2 < n && !(codigo[i] == '"' && codigo[i + 1] == '"' && codigo[i + 2] == '"')) {
                        if (codigo[i] == '\n') linha++
                        i++
                    }
                    i += 3
                } else {
                    i++
                    while (i < n && codigo[i] != '"') {
                        if (codigo[i] == '\\' && i + 1 < n) i += 2 else i++
                    }
                    i++
                }
                continue
            }
            if (codigo.startsWith(nomeFuncao, i)) {
                val antesOk = i == 0 || (!codigo[i - 1].isLetterOrDigit() && codigo[i - 1] != '_')
                var j = i + nomeFuncao.length
                while (j < n && codigo[j].isWhitespace()) j++
                if (antesOk && j < n && codigo[j] == '(') {
                    val inicioArgs = j + 1
                    val linhaInicio = linha
                    var prof = 1
                    var k = inicioArgs
                    while (k < n && prof > 0) {
                        val ch = codigo[k]
                        if (ch == '\n') linha++
                        if (ch == '/' && k + 1 < n && codigo[k + 1] == '/') {
                            while (k < n && codigo[k] != '\n') k++
                            continue
                        }
                        if (ch == '/' && k + 1 < n && codigo[k + 1] == '*') {
                            k += 2
                            while (k + 1 < n && !(codigo[k] == '*' && codigo[k + 1] == '/')) {
                                if (codigo[k] == '\n') linha++
                                k++
                            }
                            k += 2
                            continue
                        }
                        if (ch == '"') {
                            k++
                            while (k < n && codigo[k] != '"') {
                                if (codigo[k] == '\\' && k + 1 < n) k += 2 else k++
                            }
                            k++
                            continue
                        }
                        if (ch == '(') prof++ else if (ch == ')') prof--
                        k++
                    }
                    resultados += linhaInicio to codigo.substring(inicioArgs, (k - 1).coerceAtLeast(inicioArgs))
                    i = k
                    continue
                }
            }
            i++
        }
        return resultados
    }
}

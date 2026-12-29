package com.barberflow.app.contatos

import android.provider.ContactsContract.CommonDataKinds.Phone
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.ui.orderCardModel
import com.barberflow.app.clientes.SEARCH_WHITESPACE
import com.barberflow.app.clientes.filterClients
import com.barberflow.app.clientes.formatPhone
import com.barberflow.app.clientes.hasCompletePhoneKey
import com.barberflow.app.clientes.isUnicodeSpace
import com.barberflow.app.clientes.normalizeSearchText
import com.barberflow.app.clientes.phoneComparisonKey
import com.barberflow.app.clientes.phoneMatchesDigitQuery
import com.barberflow.app.clientes.phonesMatchForComparison
import com.barberflow.app.clientes.sortClientsForDisplay
import com.barberflow.app.clientes.stripPhoneInvisibleAndControls
import com.barberflow.app.clientes.trimUnicodeSpaces
import com.barberflow.app.data.ClientEntity
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ContatosUnicode0451Test {
    private val unicodeSpaces = listOf(
        ' ', '\t', '\n', '\r', '\u0085', '\u00A0', '\u1680',
        '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005',
        '\u2006', '\u2007', '\u2008', '\u2009', '\u200A',
        '\u2028', '\u2029', '\u202F', '\u205F', '\u3000',
    )

    @Test(timeout = 30_000)
    fun `isUnicodeSpace and trimUnicodeSpaces handle ASCII, NEL, NBSP and all Unicode spaces`() {
        for (ch in unicodeSpaces) {
            assertTrue("deveria reconhecer U+%04X".format(ch.code), isUnicodeSpace(ch))
            assertEquals("Ana", "${ch}Ana${ch}".trimUnicodeSpaces())
            assertEquals("", "$ch$ch".trimUnicodeSpaces())
            assertEquals("Ana${ch}Souza", "${ch}Ana${ch}Souza${ch}".trimUnicodeSpaces())
            assertEquals("a b", SEARCH_WHITESPACE.replace("a${ch}b", " "))
        }
        assertFalse(isUnicodeSpace('a'))
        assertFalse(isUnicodeSpace('\u200B'))
        assertFalse(isUnicodeSpace('\u200D'))
        assertEquals("", "".trimUnicodeSpaces())
        assertEquals("Maria", "Maria".trimUnicodeSpaces())
    }

    @Test(timeout = 30_000)
    fun `normalizeSearchText and filterClients match across thin, ideographic and line separator spaces`() {
        val clients = listOf(
            ClientEntity("c1", "João Pedro", "(34) 99123-4567"),
            ClientEntity("c2", "Ana Paula", "+376 123 456"),
        )
        assertEquals("joao pedro", normalizeSearchText("\u1680João\u2009\u3000\u2028\u2029\u205FPedro\u200A"))
        assertEquals("", normalizeSearchText("\u1680\u2000\u2009\u2028\u2029\u205F\u3000\u0085\u00A0"))
        assertEquals(listOf("c1"), filterClients(clients, "joao\u3000pedro").map { it.id })
        assertEquals(listOf("c1"), filterClients(clients, "joao\u2009pedro").map { it.id })
        assertEquals(clients, filterClients(clients, "\u2003\u3000\u2028"))
    }

    @Test(timeout = 30_000)
    fun `stripPhoneInvisibleAndControls strips Cf, tags, line separators and lone surrogates while keeping valid pairs`() {
        val clean = "+55 34 99123-4567"
        assertSame(clean, stripPhoneInvisibleAndControls(clean))

        val emoji = "\uD83D\uDCF1"
        val dirty = "\u200E\u200D\u2061\u2064\u2028\u2029\u0007\u009B\uDB40\uDC01\uD83D+55 34 99123-4567$emoji\uDC00\uFEFF"
        assertEquals("+55 34 99123-4567$emoji", stripPhoneInvisibleAndControls(dirty))
    }

    @Test(timeout = 30_000)
    fun `hasCompletePhoneKey and foreign comparisons unify short plus and 00 numbers without breaking Brazilian keys`() {
        assertTrue(hasCompletePhoneKey("+376 123 456"))
        assertTrue(hasCompletePhoneKey("00376 123 456"))
        assertTrue(hasCompletePhoneKey("+1 555 1234"))
        assertTrue(hasCompletePhoneKey("001 555 1234"))
        assertFalse(hasCompletePhoneKey("+376 12 34"))
        assertFalse(hasCompletePhoneKey("00376 12 34"))
        assertFalse(hasCompletePhoneKey("001234567"))
        assertFalse(hasCompletePhoneKey("000123456"))
        // 000 com 10 dígitos não é tratado como prefixo internacional 00: cai no ramo nacional sem remover 00.
        assertEquals("0001234567", phoneComparisonKey("0001234567"))
        assertTrue(hasCompletePhoneKey("0001234567"))

        assertTrue(hasCompletePhoneKey("(34) 3212-4567"))
        assertTrue(hasCompletePhoneKey("0055 34 99123-4567"))
        assertFalse(hasCompletePhoneKey("99123-4567"))
        assertFalse(hasCompletePhoneKey("3212-4567"))
        assertFalse(hasCompletePhoneKey("+55 99123-4567"))

        assertTrue(phonesMatchForComparison("+376 123 456", "00376 123 456"))
        assertTrue(phonesMatchForComparison("+1 555 1234", "001 555 1234"))
        assertFalse(phonesMatchForComparison("+376 123 456", "00376 123 457"))
        assertFalse(phonesMatchForComparison("(51) 91234-5678", "00351 912 345 678"))

        assertEquals("00376123456", phoneComparisonKey("00376 123 456"))
        assertEquals("376123456", phoneComparisonKey("+376 123 456"))
        assertTrue(phoneMatchesDigitQuery("00376 123 456", "+376 123"))
        assertTrue(phoneMatchesDigitQuery("+376 123 456", "00376 123"))
        assertTrue(phoneMatchesDigitQuery("001 555 1234", "+1 555 1234"))
        assertFalse(phoneMatchesDigitQuery("+1 555 1234", "00376 123"))
    }

    @Test(timeout = 30_000)
    fun `formatPhone bounds fallback outputs to 256 chars and preserves 00, extensions and non-BR DDDs`() {
        val longForeign = "+" + "1".repeat(300)
        assertEquals(256, formatPhone(longForeign).length)

        val longDoubleZero = "00" + "3".repeat(300)
        assertEquals(256, formatPhone(longDoubleZero).length)

        val longWithHash = "11 3245-6789#" + "9".repeat(300)
        assertEquals(256, formatPhone(longWithHash).length)

        val longWithEmojiAtBoundary = "ramal " + "1".repeat(249) + "\uD83D\uDCF1" + "9"
        val formattedEmoji = formatPhone(longWithEmojiAtBoundary)
        assertTrue(formattedEmoji.length <= 256)
        assertFalse(Character.isHighSurrogate(formattedEmoji.last()))

        assertEquals("00376 123 456", formatPhone("00376 123 456"))
        assertEquals("11 3245-6789#12", formatPhone("11 3245-6789#12"))
        assertEquals("11 3245-6789*12", formatPhone("11 3245-6789*12"))
        assertEquals("0800 123 4567", formatPhone("0800 123 4567"))
    }

    @Test(timeout = 30_000)
    fun `sortClientsForDisplay memoized pt-BR collator is deterministic under concurrent calls`() {
        val input = listOf(
            ClientEntity("1", "Zélia", ""),
            ClientEntity("2", "Átila", ""),
            ClientEntity("3", "ana", ""),
            ClientEntity("4", "Érico", ""),
            ClientEntity("5", "Atila", ""),
            ClientEntity("6", "Carlos", ""),
        )
        val expectedIds = listOf("3", "5", "2", "6", "4", "1")
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..16).map {
                Callable { sortClientsForDisplay(input).map { it.id } }
            }
            val results = pool.invokeAll(tasks).map { it.get() }
            for (result in results) {
                assertEquals(expectedIds, result)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test(timeout = 30_000)
    fun `NomeWhatsApp probe helpers detect invisible fillers, tags, ZWJ, keycaps and masked wa prefix`() {
        assertTrue(isIgnoredNameProbeCodePoint(0x200D))
        assertTrue(isIgnoredNameProbeCodePoint(0xFE0E))
        assertTrue(isIgnoredNameProbeCodePoint(0xFE0F))
        assertTrue(isIgnoredNameProbeCodePoint(0x20E3))
        assertTrue(isIgnoredNameProbeCodePoint(0x034F))
        assertTrue(isIgnoredNameProbeCodePoint(0x115F))
        assertTrue(isIgnoredNameProbeCodePoint(0x17B4))
        assertTrue(isIgnoredNameProbeCodePoint(0x180E))
        assertTrue(isIgnoredNameProbeCodePoint(0x2800))
        assertTrue(isIgnoredNameProbeCodePoint(0x3164))
        assertTrue(isIgnoredNameProbeCodePoint(0xFFA0))
        assertTrue(isIgnoredNameProbeCodePoint(0x2061))
        assertTrue(isIgnoredNameProbeCodePoint(0xE0001))
        assertTrue(isIgnoredNameProbeCodePoint(0xE007F))
        assertFalse(isIgnoredNameProbeCodePoint('A'.code))

        assertEquals("wa:123", stripIgnoredNameProbeCodePoints("w\u200Da\uDB40\uDC01:\u2800123"))
        assertEquals("Ana \uD83D\uDC69\u200D\uD83D\uDCBB", contactDisplayName("Ana\u00A0\u200B\uD83D\uDC69\u200D\uD83D\uDCBB"))
        assertTrue(isReadableContactName("Ana \uD83D\uDC69\u200D\uD83D\uDCBB"))
        assertFalse(isReadableContactName("\u200D\uFE0F\u2800\u3164\uDB40\uDC01"))
        assertFalse(isReadableContactName("\u1680\u3000\u0085"))

        assertTrue(isReadableDisplayName("Ana Paula"))
        assertFalse(isReadableDisplayName("wa:1234"))
        assertFalse(isReadableDisplayName("w\u200Da:1234"))
        assertFalse(isReadableDisplayName("\u2800\u3164\uFE0E\u20E3\uDB40\uDC20"))
        assertNull(nomeParaOrigem("\u2800\u3164\u200D\uDB40\uDC01"))
        assertEquals("Ana", nomeParaOrigem("\u3000Ana\u202F"))
    }

    @Test(timeout = 30_000)
    fun `isMatchableLabel handles pause signs with at least 8 digits and preserves short numeric labels`() {
        assertTrue(pareceRotuloDeTelefone("011 3245-6789,12"))
        assertTrue(pareceRotuloDeTelefone("011 3245-6789;12"))
        assertTrue(pareceRotuloDeTelefone("011 3245-6789#12"))
        assertTrue(pareceRotuloDeTelefone("011 3245-6789*12"))
        assertFalse(isMatchableLabel("011 3245-6789#12"))
        assertFalse(isMatchableLabel("011 3245-6789*12"))
        assertFalse(isMatchableLabel("\u2800~Carlos"))
        assertFalse(isMatchableLabel("\u200DConversa"))

        // Menos de 8 dígitos não é telefone completo.
        assertFalse(pareceRotuloDeTelefone("1234567"))
        assertTrue(isMatchableLabel("1234567"))
    }

    @Test(timeout = 30_000)
    fun `numeroNormalizadoConfiavel, temDdd, TelefonesVistos and reconhecerContatos accept short international numbers`() {
        assertEquals("+376 123 456", numeroNormalizadoConfiavel("+376 123 456"))
        assertEquals("+1 555 1234", numeroNormalizadoConfiavel("+1 555 1234"))
        assertEquals("+5534998112020", numeroNormalizadoConfiavel("+5534998112020"))
        assertNull(numeroNormalizadoConfiavel("+55 99123-4567"))
        assertNull(numeroNormalizadoConfiavel("+376 12 34"))
        assertNull(numeroNormalizadoConfiavel("+1234567890123456"))
        assertNull(numeroNormalizadoConfiavel("376123456"))

        val numPlus = NumeroContato("+376 123 456", null, Phone.TYPE_MOBILE, null)
        val num00 = NumeroContato("00376 123 456", null, Phone.TYPE_MOBILE, null)
        val numShortBr = NumeroContato("99123-4567", null, Phone.TYPE_MOBILE, null)
        assertTrue(numPlus.temDdd())
        assertTrue(num00.temDdd())
        assertFalse(numShortBr.temDdd())
        assertTrue(mesmoTelefoneSemDuvidaDeDdd(numPlus, num00))

        val vistos = TelefonesVistos()
        vistos.adicionar(numPlus)
        assertTrue(vistos.contem(num00))
        assertFalse(vistos.contem(numShortBr))

        val contato = ContatoCelular(1L, "k-andorra", "Ana Andorra", listOf(num00))
        val cliente = ClientEntity("c-andorra", "Ana Andorra", "+376 123 456")
        val reconhecido = reconhecerContatos(listOf(contato), listOf(cliente), emptyList(), truncado = false).single()
        assertEquals(Reconhecimento.JaECliente("c-andorra"), reconhecido.reconhecimento)
    }

    @Test(timeout = 30_000)
    fun `orderCardModel sanitizes customerNameSnapshot against bidi, controls, fillers and masked wa prefix`() {
        fun cardFor(snapshot: String) = orderCardModel(
            order = OrderWithItems(
                order = Order(
                    id = "ord-1",
                    orderNumber = 1,
                    clientId = "cli-1",
                    conversationId = "wa:1",
                    status = OrderStatus.NEW,
                    subtotalCents = 1000L,
                    depositTotalCents = 0L,
                    deliveryFeeCents = 0L,
                    totalCents = 1000L,
                    paymentMethod = PaymentMethod.PIX,
                    cashChangeForCents = null,
                    pixPrepayRequired = false,
                    neighborhoodId = "b-1",
                    neighborhoodName = "Centro",
                    deliveryAddress = "Rua A, 10",
                    deliveryReference = "",
                    hasLocationPin = false,
                    customerNameSnapshot = snapshot,
                    customerPhoneSnapshot = "5534999990000",
                    isNewCustomer = false,
                    containsAlcohol = false,
                    age18ConfirmedAt = null,
                    needsBottleExchange = false,
                    estimatedDeliveryLabel = "30 min",
                    createdAt = 1_766_000_000_000L,
                ),
                items = emptyList(),
            ),
            nowEpochMs = 1_766_000_060_000L,
            zone = ZoneId.of("America/Sao_Paulo"),
        )

        assertEquals("Maria Silva", cardFor("\u200E\u0007Maria\u0085Silva\u009B").customerName)
        assertEquals("Ana \uD83D\uDC69\u200D\uD83D\uDCBB", cardFor("Ana \uD83D\uDC69\u200D\uD83D\uDCBB").customerName)
        assertEquals("Cliente", cardFor("w\u200Da:123").customerName)
        assertEquals("Cliente", cardFor("\u2800\u3164\uDB40\uDC01").customerName)
        assertEquals("Cliente", cardFor("   \u0085  ").customerName)
    }
}

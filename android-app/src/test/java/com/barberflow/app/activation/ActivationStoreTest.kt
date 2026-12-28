package com.barberflow.app.activation

import android.util.AtomicFile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ActivationStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var file: File
    private lateinit var store: FileActivationStore

    @Before fun setUp() {
        file = File(temporary.root, "activation.v1")
        store = FileActivationStore(file)
    }

    @Test fun missingFile_readsNull() {
        assertNull(store.read())
    }

    @Test fun roundTrip_isPlainUtf8_andSurvivesNewInstance() {
        val token = "AAAAAAAAAA.BBBBBBBBBB.CCCCCCCCCCCCCCCCCCCC-_"
        store.write(token)
        assertEquals(token, FileActivationStore(file).read())
        assertEquals(token, String(file.readBytes(), Charsets.UTF_8)) // UTF-8 puro, sem envelope
    }

    @Test fun write_replacesPreviousValue() {
        store.write("primeiro")
        store.write("segundo")
        assertEquals("segundo", store.read())
    }

    @Test fun exactlyLimit_isAccepted_andOneOverIsRejectedWithoutTouchingFile() {
        val limit = 16 * 1024
        store.write("B".repeat(limit))
        assertEquals(limit, store.read()!!.length)
        store.write("ok")
        assertThrows(ActivationStorageException::class.java) { store.write("B".repeat(limit + 1)) }
        assertEquals("ok", store.read()) // valor anterior intacto
    }

    @Test fun multibyteOverLimit_isRejected() {
        // 9.000 caracteres de 2 bytes passam o limite de caracteres mas não o de bytes
        assertThrows(ActivationStorageException::class.java) { store.write("é".repeat(9_000)) }
        assertFalse(file.exists())
    }

    @Test fun emptyWrite_isRejected() {
        assertThrows(ActivationStorageException::class.java) { store.write("") }
        assertFalse(file.exists())
    }

    @Test fun oversizeFile_isRejectedOnRead() {
        file.writeBytes(ByteArray(17 * 1024) { 'A'.code.toByte() })
        assertThrows(ActivationStorageException::class.java) { store.read() }
    }

    @Test fun hugeFile_isRejectedWithoutReadingItAll() {
        file.writeBytes(ByteArray(3 * 1024 * 1024) { 'A'.code.toByte() })
        assertThrows(ActivationStorageException::class.java) { store.read() }
    }

    @Test fun emptyFile_isRejectedOnRead() {
        file.writeBytes(ByteArray(0))
        assertThrows(ActivationStorageException::class.java) { store.read() }
    }

    @Test fun invalidUtf8_isRejectedOnRead() {
        file.writeBytes(byteArrayOf(0x41, 0xC3.toByte(), 0x28, 0xFF.toByte()))
        assertThrows(ActivationStorageException::class.java) { store.read() }
    }

    @Test fun corruptFile_canBeReplacedByWrite() {
        file.writeBytes(ByteArray(17 * 1024) { 'A'.code.toByte() })
        assertThrows(ActivationStorageException::class.java) { store.read() }
        store.write("novo-valor-valido")
        assertEquals("novo-valor-valido", store.read())
    }

    @Test fun directoryWhereFileShouldBe_failsClosedWithoutOtherException() {
        file.mkdirs()
        assertThrows(ActivationStorageException::class.java) { store.read() }
        // AtomicFile pode empurrar o diretório para .bak e gravar o arquivo de verdade: tudo bem,
        // desde que "gravou" signifique "dá para ler de volta". Nunca uma exceção de outro tipo.
        val wrote = runCatching { store.write("x") }
        if (wrote.isSuccess) assertEquals("x", store.read())
        else assertTrue(wrote.exceptionOrNull() is ActivationStorageException)
    }

    @Test fun corruptedContent_throwsCorruptedSubclass_whileIoErrorThrowsBaseException() {
        val corruptedCases = listOf(
            "vazio" to ByteArray(0),
            "17 KiB" to ByteArray(17 * 1024) { 'A'.code.toByte() },
            "UTF-8 inválido" to byteArrayOf(0x41, 0xC3.toByte(), 0x28, 0xFF.toByte()),
        )
        for ((name, bytes) in corruptedCases) {
            file.writeBytes(bytes)
            val error = assertThrows(name, CorruptedActivationStorageException::class.java) { store.read() }
            assertTrue(name, ActivationStorageException::class.java.isInstance(error))
        }

        file.delete()
        file.mkdirs()
        val ioError = assertThrows(ActivationStorageException::class.java) { store.read() }
        assertFalse("falha real de leitura não pode ser tratada como conteúdo estragado", ioError is CorruptedActivationStorageException)
    }

    @Test fun interruptedWrite_backupIsRecovered() {
        // Queda de energia no meio da troca: sobra só o .bak com o valor anterior.
        store.write("valor-anterior")
        val backup = File(file.path + ".bak")
        file.copyTo(backup)
        file.delete()
        assertEquals("valor-anterior", FileActivationStore(file).read())
    }

    @Test fun clear_removesEverything_andIsIdempotent() {
        store.write("x")
        File(file.path + ".bak").writeText("velho")
        store.clear()
        assertFalse(file.exists())
        assertFalse(File(file.path + ".bak").exists())
        assertNull(store.read())
        store.clear() // segunda vez não lança
    }

    @Test fun write_createsMissingParentDirectory() {
        val nested = FileActivationStore(File(temporary.root, "a/b/activation.v1"))
        nested.write("ok")
        assertEquals("ok", nested.read())
        assertTrue(File(temporary.root, "a/b/activation.v1").isFile)
    }

    @Test
    @Config(sdk = [34])
    fun orphanedNewFile_fromInterruptedFirstWrite_isCleanedAndReadsNull() {
        // Queda durante a primeira gravação no Android 11+: sobra só activation.v1.new, sem base nem .bak.
        AtomicFile(file).startWrite().use { it.write("escrita-inacabada".toByteArray(Charsets.UTF_8)) }
        val pending = File(file.path + ".new")
        assertTrue(pending.exists())
        assertFalse(file.exists())
        assertFalse(File(file.path + ".bak").exists())

        assertNull(store.read())
        assertFalse(pending.exists())

        store.write("ativacao-valida")
        assertEquals("ativacao-valida", store.read())
    }

    // ---- o arquivo do relógio do teste grátis (emenda 4) ----

    @Test fun clockFile_missing_readsNull_andRoundTripSurvivesNewInstance() {
        val clockFile = File(temporary.root, "activation-clock.v1")
        val clock = FileActivationClockStore(clockFile)
        assertNull(clock.read())
        val moment = java.time.Instant.parse("2026-12-24T03:04:05.678Z")
        clock.write(moment)
        assertEquals(moment, FileActivationClockStore(clockFile).read())
        clock.write(moment.plusSeconds(60))
        assertEquals(moment.plusSeconds(60), clock.read())
    }

    @Test fun clockFile_unreadable_isTreatedAsAbsent_neverThrows() {
        val clockFile = File(temporary.root, "activation-clock.v1")
        val clock = FileActivationClockStore(clockFile)
        val garbage = listOf(
            "lixo" to "isto não é um instante".toByteArray(),
            "vazio" to ByteArray(0),
            "binário" to byteArrayOf(0, -1, -2, 0x7f, 0xC3.toByte()),
            "gigante" to ByteArray(200_000) { '7'.code.toByte() },
            "número fora do intervalo" to "99999999999999999999999".toByteArray(),
            "negativo" to "-5".toByteArray(),
        )
        for ((name, bytes) in garbage) {
            clockFile.writeBytes(bytes)
            assertNull(name, clock.read())
        }
        // uma pasta no lugar do arquivo: read continua devolvendo null, sem lançar
        clockFile.delete()
        clockFile.mkdirs()
        assertNull(clock.read())
    }

    @Test fun clockFile_isNotTheActivationFile() {
        // Os dois arquivos nunca se misturam: gravar um não cria nem altera o outro.
        val clockFile = File(temporary.root, "activation-clock.v1")
        FileActivationClockStore(clockFile).write(java.time.Instant.parse("2026-12-24T00:00:00Z"))
        assertNull(store.read())
        assertFalse(file.exists())
        store.write("token")
        assertEquals(java.time.Instant.parse("2026-12-24T00:00:00Z"), FileActivationClockStore(clockFile).read())
    }

    @Test fun clockFile_pendingJump_roundTripClearAndCorrupted() {
        val clockFile = File(temporary.root, "activation-clock.v1")
        val jumpFile = File(temporary.root, "activation-clock.v1.jump")
        val moment = java.time.Instant.parse("2026-12-24T03:04:05Z")
        val clock = FileActivationClockStore(clockFile)
        clock.write(moment)

        assertNull(clock.readPendingJump())

        val withBoot = PendingClockJump(
            wallMs = 1_770_000_000_000L,
            uptimeMs = 45_000L,
            accumulatedUptimeMs = 123_456L,
            bootCount = 7,
        )
        clock.writePendingJump(withBoot)
        assertEquals("1770000000000:45000:123456:7", jumpFile.readText(Charsets.US_ASCII))
        assertEquals(withBoot, FileActivationClockStore(clockFile).readPendingJump())
        assertEquals("salto pendente não corrompe activation-clock.v1", moment, FileActivationClockStore(clockFile).read())

        val withoutBoot = PendingClockJump(
            wallMs = 1_770_000_123_000L,
            uptimeMs = 99_000L,
            accumulatedUptimeMs = 67_890L,
            bootCount = null,
        )
        clock.writePendingJump(withoutBoot)
        assertEquals("1770000123000:99000:67890:", jumpFile.readText(Charsets.US_ASCII))
        assertEquals(withoutBoot, FileActivationClockStore(clockFile).readPendingJump())

        // Formato legado Adega 0.4.49 (3 campos: wallMs:uptimeMs:bootCountOrEmpty) continua legível com acumulado 0.
        jumpFile.writeText("1770000000000:45000:7", Charsets.US_ASCII)
        assertEquals(
            PendingClockJump(wallMs = 1_770_000_000_000L, uptimeMs = 45_000L, accumulatedUptimeMs = 0L, bootCount = 7),
            FileActivationClockStore(clockFile).readPendingJump(),
        )
        jumpFile.writeText("1770000000000:45000:", Charsets.US_ASCII)
        assertEquals(
            PendingClockJump(wallMs = 1_770_000_000_000L, uptimeMs = 45_000L, accumulatedUptimeMs = 0L, bootCount = null),
            FileActivationClockStore(clockFile).readPendingJump(),
        )

        val corrupted = listOf(
            "lixo",
            "123:456",
            "0:10:1",
            "100:-1:1",
            "100:10:-2",
            "100:10:-1:1",
            "100:10:0:-1",
            "100:10:0:abc",
            "100:10::1",
            "100:10:0:1:2",
            "999999999999999999999:10:1",
            "x".repeat(200),
        )
        for (raw in corrupted) {
            jumpFile.writeText(raw, Charsets.US_ASCII)
            assertNull("corrompido=$raw", clock.readPendingJump())
            assertEquals("activation-clock.v1 segue legível mesmo com .jump corrompido", moment, clock.read())
        }

        clock.writePendingJump(null)
        assertNull(clock.readPendingJump())
        assertFalse(jumpFile.exists())
        // Sobrou .jump.new de queda em API 30+: writePendingJump(null) também remove.
        val jumpNewFile = File(temporary.root, "activation-clock.v1.jump.new")
        jumpNewFile.writeText("123:456:0:1", Charsets.US_ASCII)
        clock.writePendingJump(null)
        assertFalse(jumpNewFile.exists())
        // Idempotente quando o arquivo já não existe.
        clock.writePendingJump(null)

        val invalid = listOf(
            PendingClockJump(wallMs = 0L, uptimeMs = 10L, bootCount = 1),
            PendingClockJump(wallMs = 100L, uptimeMs = -1L, bootCount = 1),
            PendingClockJump(wallMs = 100L, uptimeMs = 10L, accumulatedUptimeMs = -1L, bootCount = 1),
            PendingClockJump(wallMs = 100L, uptimeMs = 10L, accumulatedUptimeMs = 253_402_300_800_000L, bootCount = 1),
            PendingClockJump(wallMs = 100L, uptimeMs = 10L, bootCount = -1),
        )
        for (bad in invalid) {
            var threw = false
            try {
                clock.writePendingJump(bad)
            } catch (_: ActivationStorageException) {
                threw = true
            }
            assertTrue("esperava ActivationStorageException para $bad", threw)
        }
    }
}

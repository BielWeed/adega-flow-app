package com.barberflow.app.account

import java.io.File
import java.io.RandomAccessFile
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AccountStorageTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var file: File
    private lateinit var key: SecretKey
    private lateinit var storage: AndroidAccountStorage
    private val payload = """{"accessToken":"secret-token","name":"João"}"""

    @Before fun setUp() {
        file = File(temporary.root, "account.v1")
        key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        storage = AndroidAccountStorage(file) { key }
    }

    @Test fun missingStorageReturnsNullWithoutLoadingKey() {
        assertNull(AndroidAccountStorage(file) { error("must not read key") }.read())
    }

    @Test fun realAesRoundTripSurvivesNewInstanceAndDoesNotStorePlaintext() {
        storage.write(payload)
        assertEquals(payload, AndroidAccountStorage(file) { key }.read())
        assertFalse(file.readText().contains("secret-token"))
        assertFalse(file.readBytes().contentEquals(payload.toByteArray()))
    }

    @Test fun eachWriteUsesDifferentIv() {
        storage.write(payload)
        val first = file.readBytes()
        storage.write(payload)
        val second = file.readBytes()
        assertFalse(first.contentEquals(second))
        assertEquals(payload, storage.read())
    }

    @Test fun tamperingAndTruncationNeverReturnPartialPayload() {
        storage.write(payload)
        val original = file.readBytes()
        for (offset in listOf(0, 5, original.lastIndex)) {
            val changed = original.clone()
            changed[offset] = (changed[offset].toInt() xor 1).toByte()
            file.writeBytes(changed)
            safeFailure { storage.read() }
        }
        file.writeBytes(original.copyOf(12))
        safeFailure { storage.read() }
    }

    @Test fun wrongKeyFailsClosedAndPreservesCiphertext() {
        storage.write(payload)
        val before = file.readBytes()
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        safeFailure { AndroidAccountStorage(file) { otherKey }.read() }
        assertArrayEquals(before, file.readBytes())
        assertEquals(payload, storage.read())
    }

    @Test fun writeLimitCountsUtf8BytesAndPreservesPreviousData() {
        val boundary = "a".repeat(64 * 1024)
        storage.write(boundary)
        assertEquals(boundary, storage.read())
        safeFailure { storage.write(boundary + "a") }
        safeFailure { storage.write("á".repeat(32769)) }
        assertEquals(boundary, storage.read())
    }

    @Test fun oversizedFileRejectedBeforeCryptoOrPayloadAllocation() {
        RandomAccessFile(file, "rw").use { it.setLength(8L * 1024 * 1024) }
        var keyAccesses = 0
        safeFailure { AndroidAccountStorage(file) { keyAccesses++; key }.read() }
        assertEquals(0, keyAccesses)
    }

    @Test fun unavailableKeyDoesNotReplaceExistingFileAndLeaksNoCause() {
        storage.write(payload)
        val before = file.readBytes()
        val broken = AndroidAccountStorage(file) { error("secret-token provider detail") }
        safeFailure { broken.read() }
        safeFailure { broken.write("replacement") }
        assertArrayEquals(before, file.readBytes())
        assertEquals(payload, storage.read())
    }

    @Test fun clearDeletesOnlyAccountFileAndIsIdempotent() {
        val neighbor = File(temporary.root, "installation.id").apply { writeText("keep") }
        storage.write(payload)
        storage.clear()
        storage.clear()
        assertNull(storage.read())
        assertEquals("keep", neighbor.readText())
        storage.write(payload)
        assertEquals(payload, storage.read())
    }

    @Test @Config(sdk = [34]) fun failedPublicationNeverReportsSuccessfulWrite() {
        assertTrue(file.mkdir())
        File(file, "occupied").writeText("keep")
        safeFailure { storage.write(payload) }
        assertEquals("keep", File(file, "occupied").readText())
    }

    private fun safeFailure(block: () -> Any?) {
        try { block(); fail("must fail closed") } catch (error: AccountStorageException) {
            assertNull(error.cause)
            assertFalse(error.message.orEmpty().contains("secret-token"))
        }
    }
}

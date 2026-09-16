package com.barberflow.app.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface AccountStorage {
    fun read(): String?
    fun write(value: String)
    fun clear()
}

class AccountStorageException : Exception("Não foi possível acessar os dados protegidos da conta.")

class AndroidAccountStorage(private val file: File, private val keyProvider: () -> SecretKey) : AccountStorage {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, FILE_NAME),
        androidKeyProvider(File(context.noBackupFilesDir, FILE_NAME)),
    )

    override fun read(): String? = synchronized(lock) {
        val atomic = AtomicFile(file)
        if (!file.exists() && !File(file.path + ".bak").exists()) return@synchronized null
        try {
            val encoded = atomic.openRead().use { input ->
                val size = input.channel.size()
                if (size !in MIN_FILE_BYTES.toLong()..MAX_FILE_BYTES.toLong()) throw AccountStorageException()
                // Bound the read independently of the initial size (file could grow).
                val buffer = ByteArray(MAX_FILE_BYTES + 1)
                var count = 0
                while (count < buffer.size) {
                    val read = input.read(buffer, count, buffer.size - count)
                    if (read == -1) break
                    count += read
                }
                if (count !in MIN_FILE_BYTES..MAX_FILE_BYTES) throw AccountStorageException()
                buffer.copyOf(count)
            }
            if (!encoded.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw AccountStorageException()
            val iv = encoded.copyOfRange(MAGIC.size, MAGIC.size + IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(128, iv))
            cipher.updateAAD(AAD)
            val plaintext = cipher.doFinal(encoded, MAGIC.size + IV_BYTES, encoded.size - MAGIC.size - IV_BYTES)
            try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(plaintext)).toString()
            } finally {
                plaintext.fill(0)
            }
        } catch (_: Exception) {
            throw AccountStorageException()
        }
    }

    override fun write(value: String): Unit = synchronized(lock) {
        // UTF-8 bytes can exceed String.length; avoid converting unbounded input.
        if (value.length > MAX_PAYLOAD_BYTES) throw AccountStorageException()
        val plaintext = value.toByteArray(Charsets.UTF_8)
        try {
            if (plaintext.size > MAX_PAYLOAD_BYTES) throw AccountStorageException()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // AndroidKeyStore requires provider-generated random IVs on encrypt.
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
            if (cipher.iv.size != IV_BYTES) throw AccountStorageException()
            cipher.updateAAD(AAD)
            val encoded = MAGIC + cipher.iv + cipher.doFinal(plaintext)
            val atomic = AtomicFile(file)
            var stream: FileOutputStream? = null
            try {
                stream = atomic.startWrite()
                stream.write(encoded)
                stream.fd.sync()
                atomic.finishWrite(stream)
                stream = null
                // AtomicFile logs some publication failures instead of throwing.
                // Read the base directly: openRead may discard the pending .new file.
                if (!file.isFile || file.length() != encoded.size.toLong() ||
                    file.inputStream().use { input ->
                        val published = ByteArray(encoded.size)
                        var count = 0
                        while (count < published.size) {
                            val read = input.read(published, count, published.size - count)
                            if (read < 0) break
                            count += read
                        }
                        count == published.size && input.read() == -1 && published.contentEquals(encoded)
                    }.not()) {
                    throw AccountStorageException()
                }
            } catch (_: Exception) {
                stream?.let { pending -> runCatching { atomic.failWrite(pending) } }
                throw AccountStorageException()
            }
        } catch (_: Exception) {
            throw AccountStorageException()
        } finally {
            plaintext.fill(0)
        }
    }

    override fun clear(): Unit = synchronized(lock) {
        try {
            AtomicFile(file).delete()
            if (file.exists() || File(file.path + ".bak").exists() || File(file.path + ".new").exists()) {
                throw AccountStorageException()
            }
        } catch (_: Exception) {
            throw AccountStorageException()
        }
    }

    companion object {
        private const val FILE_NAME = "account.v1"
        private const val KEY_ALIAS = "barber_flow_account_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val MAX_PAYLOAD_BYTES = 64 * 1024
        private const val IV_BYTES = 12
        private val MAGIC = byteArrayOf(0x42, 0x46, 0x41, 0x43, 1)
        private val AAD = "com.barberflow.app/account/v1".toByteArray(Charsets.UTF_8)
        private const val MIN_FILE_BYTES = 5 + IV_BYTES + 16
        private const val MAX_FILE_BYTES = MAX_PAYLOAD_BYTES + MIN_FILE_BYTES
        private val lock = Any()

        private fun androidKeyProvider(file: File): () -> SecretKey = {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: throw AccountStorageException()
            } else {
                // Missing keys never silently replace keys for existing ciphertext.
                if (file.exists() || File(file.path + ".bak").exists() || File(file.path + ".new").exists()) {
                    throw AccountStorageException()
                }
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                    init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build())
                }.generateKey()
            }
        }
    }
}

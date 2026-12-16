package com.barberflow.licensetool

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64

/**
 * Cofre local da chave de venda e do registro de códigos de ativação emitidos.
 *
 * A chave privada fica somente no arquivo `chave-venda.pk8` dentro da pasta informada e nunca é
 * exibida nem registrada em mensagens de erro.
 */
class KeyVault(private val dir: File) {
    private val privateKeyFile = File(dir, PRIVATE_KEY_FILE)
    private val kidFile = File(dir, KID_FILE)
    private val registerFile = File(dir, REGISTER_FILE)

    /**
     * Gera um novo par EC P-256, grava a chave privada em PKCS#8 (`chave-venda.pk8`) e o
     * identificador em `chave-venda.kid`, e devolve a chave pública em SPKI Base64.
     *
     * Lança [IllegalStateException] se `chave-venda.pk8` já existir (nunca sobrescreve).
     */
    fun create(kid: String): String {
        require(
            kid.isNotBlank() &&
                kid.length <= 128 &&
                kid.none { it.isWhitespace() || it.code < 0x20 || it == '"' || it == '\\' },
        ) { "Identificador da chave (kid) inválido." }

        if (privateKeyFile.exists()) {
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        }

        Files.createDirectories(dir.toPath())

        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        val privateBytes = pair.private.encoded
        try {
            Files.write(
                privateKeyFile.toPath(),
                privateBytes,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            )
        } catch (_: FileAlreadyExistsException) {
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        } finally {
            privateBytes.fill(0.toByte())
        }

        Files.writeString(kidFile.toPath(), kid, Charsets.UTF_8)
        return Base64.getEncoder().encodeToString(pair.public.encoded)
    }

    /** Carrega o identificador (`chave-venda.kid`) e a chave privada (`chave-venda.pk8`). */
    fun load(): Pair<String, ECPrivateKey> {
        if (!privateKeyFile.exists() || !kidFile.exists()) {
            throw IllegalStateException(
                "Chave de venda não encontrada em ${dir.absolutePath}. Crie a chave primeiro com o comando nova-chave.",
            )
        }

        val kid = Files.readString(kidFile.toPath(), Charsets.UTF_8).trim()
        if (kid.isBlank()) {
            throw IllegalStateException("O arquivo $KID_FILE está vazio ou inválido.")
        }

        val privateBytes = Files.readAllBytes(privateKeyFile.toPath())
        val privateKey = try {
            val generated = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateBytes))
            generated as? ECPrivateKey
                ?: throw IllegalStateException("O arquivo $PRIVATE_KEY_FILE não contém uma chave EC válida.")
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("Não foi possível ler a chave de venda em ${dir.absolutePath}.")
        } finally {
            privateBytes.fill(0.toByte())
        }

        requireP256(privateKey.params)
        return kid to privateKey
    }

    /** Acrescenta uma linha no registro local (`registro.csv`) com o código de ativação emitido. */
    fun record(deviceCode: String, licenseId: String, token: String) {
        Files.createDirectories(dir.toPath())
        val needsHeader = !registerFile.exists() || registerFile.length() == 0L
        val timestamp = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

        val payload = buildString {
            if (needsHeader) {
                append(CSV_HEADER)
                append('\n')
            }
            append(csvCell(timestamp))
            append(',')
            append(csvCell(deviceCode))
            append(',')
            append(csvCell(licenseId))
            append(',')
            append(csvCell(token))
            append('\n')
        }

        Files.writeString(
            registerFile.toPath(),
            payload,
            Charsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    private fun csvCell(value: String): String {
        val clean = value.replace("\r", " ").replace("\n", " ")
        return if (clean.contains(',') || clean.contains('"')) {
            "\"${clean.replace("\"", "\"\"")}\""
        } else {
            clean
        }
    }

    companion object {
        const val PRIVATE_KEY_FILE = "chave-venda.pk8"
        const val KID_FILE = "chave-venda.kid"
        const val REGISTER_FILE = "registro.csv"
        const val CSV_HEADER = "data,codigo_aparelho,license_id,codigo_ativacao"
    }
}

package com.barberflow.licensetool

import com.barberflow.licensing.DeviceCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeyVaultTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun vault_createRefusesOverwrite() {
        val dir = File(tempFolder.root, "cofre-overwrite")
        val vault = KeyVault(dir)

        val publicBase64 = vault.create("bf-venda-test")
        assertTrue(publicBase64.isNotBlank())

        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicBase64)),
        ) as ECPublicKey
        requireP256(publicKey.params)

        val pkFile = File(dir, KeyVault.PRIVATE_KEY_FILE)
        val kidFile = File(dir, KeyVault.KID_FILE)
        val originalHash = sha256(pkFile.readBytes())
        assertEquals("bf-venda-test", Files.readString(kidFile.toPath(), Charsets.UTF_8))

        assertThrows(IllegalStateException::class.java) {
            vault.create("bf-venda-outro")
        }

        assertArrayEquals(originalHash, sha256(pkFile.readBytes()))
        assertEquals("bf-venda-test", Files.readString(kidFile.toPath(), Charsets.UTF_8))
    }

    @Test
    fun vault_createNeverPrintsPrivate() {
        val dir = File(tempFolder.root, "cofre-sigilo")
        val vault = KeyVault(dir)

        val originalOut = System.out
        val originalErr = System.err
        val capturedOut = ByteArrayOutputStream()
        val capturedErr = ByteArrayOutputStream()
        val publicBase64: String
        try {
            System.setOut(PrintStream(capturedOut, true, Charsets.UTF_8))
            System.setErr(PrintStream(capturedErr, true, Charsets.UTF_8))
            publicBase64 = vault.create("bf-venda-sigilo")
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
        }

        assertTrue(publicBase64.isNotBlank())
        val pkBytes = File(dir, KeyVault.PRIVATE_KEY_FILE).readBytes()
        val (_, loadedPrivateKey) = vault.load()

        val combinedOutput = capturedOut.toString(Charsets.UTF_8) + "\n" + capturedErr.toString(Charsets.UTF_8)
        assertPrivateMaterialAbsent(combinedOutput, pkBytes, loadedPrivateKey.s.toString(16))

        // Também valida a saída do comando CLI `nova-chave`.
        val cliDir = File(tempFolder.root, "cofre-cli-sigilo")
        val cliOut = ByteArrayOutputStream()
        val cliErr = ByteArrayOutputStream()
        val exitCode = runCli(
            args = arrayOf("nova-chave", "bf-cli-sigilo", "--pasta", cliDir.absolutePath),
            out = PrintStream(cliOut, true, Charsets.UTF_8),
            err = PrintStream(cliErr, true, Charsets.UTF_8),
        )
        assertEquals(0, exitCode)
        val cliPkBytes = File(cliDir, KeyVault.PRIVATE_KEY_FILE).readBytes()
        val (_, cliLoadedKey) = KeyVault(cliDir).load()
        val cliCombined = cliOut.toString(Charsets.UTF_8) + "\n" + cliErr.toString(Charsets.UTF_8)
        assertPrivateMaterialAbsent(cliCombined, cliPkBytes, cliLoadedKey.s.toString(16))
        assertTrue(cliOut.toString(Charsets.UTF_8).contains("pen drive", ignoreCase = true))
    }

    @Test
    fun vault_recordAppends() {
        val dir = File(tempFolder.root, "cofre-registro")
        val vault = KeyVault(dir)

        val id1 = UUID.fromString("10000000-0000-4000-8000-000000000001")
        val id2 = UUID.fromString("20000000-0000-4000-8000-000000000002")
        val code1 = DeviceCode.format(id1)
        val code2 = DeviceCode.format(id2)
        val lic1 = "30000000-0000-4000-8000-000000000001"
        val lic2 = "40000000-0000-4000-8000-000000000002"

        vault.record(code1, lic1, "tok.um.sig")
        vault.record(code2, lic2, "tok.dois.sig")

        val csvFile = File(dir, KeyVault.REGISTER_FILE)
        val lines = Files.readAllLines(csvFile.toPath(), Charsets.UTF_8)
        assertEquals(3, lines.size)
        assertEquals("data,codigo_aparelho,license_id,codigo_ativacao", lines[0])

        val cols1 = lines[1].split(',')
        assertEquals(4, cols1.size)
        Instant.parse(cols1[0])
        assertEquals(code1, cols1[1])
        assertEquals(lic1, cols1[2])
        assertEquals("tok.um.sig", cols1[3])

        val cols2 = lines[2].split(',')
        assertEquals(4, cols2.size)
        Instant.parse(cols2[0])
        assertEquals(code2, cols2[1])
        assertEquals(lic2, cols2[2])
        assertEquals("tok.dois.sig", cols2[3])
    }

    @Test
    fun cli_gerar_acceptsLenientCodeAndRejectsInvalidCode() {
        val dir = File(tempFolder.root, "cofre-cli")
        val vault = KeyVault(dir)
        val publicBase64 = vault.create("bf-venda-cli")
        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicBase64)),
        ) as ECPublicKey

        val deviceId = UUID(0x0040_0000_0000_0000L, 1L)
        val formatted = DeviceCode.format(deviceId)
        val lenientCode = formatted.lowercase().replace("-", " ").replace('0', 'O').replace('1', 'I')

        val outOk = ByteArrayOutputStream()
        val errOk = ByteArrayOutputStream()
        val codeOk = runCli(
            args = arrayOf("gerar", lenientCode, "--pasta", dir.absolutePath),
            out = PrintStream(outOk, true, Charsets.UTF_8),
            err = PrintStream(errOk, true, Charsets.UTF_8),
        )
        assertEquals(0, codeOk)
        assertEquals("", errOk.toString(Charsets.UTF_8))

        val outLines = outOk.toString(Charsets.UTF_8).trim().lines()
        assertEquals("`gerar` deve imprimir apenas o código de ativação", 1, outLines.size)
        val token = outLines[0]
        val parts = token.split('.')
        assertEquals(3, parts.size)

        val sig = Base64.getUrlDecoder().decode(parts[2])
        assertEquals(64, sig.size)
        val valid = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            verify(joseToDer(sig))
        }
        assertTrue(valid)

        // Código com erro de digitação deve retornar exit 2 e a mensagem esperada em português.
        val raw = formatted.replace("-", "")
        val replacement = if (raw[0] == '0') '2' else '0'
        val typoCode = "$replacement${raw.substring(1)}"

        val outBad = ByteArrayOutputStream()
        val errBad = ByteArrayOutputStream()
        val codeBad = runCli(
            args = arrayOf("gerar", typoCode, "--pasta", dir.absolutePath),
            out = PrintStream(outBad, true, Charsets.UTF_8),
            err = PrintStream(errBad, true, Charsets.UTF_8),
        )
        assertEquals(2, codeBad)
        assertEquals("", outBad.toString(Charsets.UTF_8))
        assertEquals(
            "Código do aparelho inválido. Peça para o barbeiro copiar de novo na aba Ativação.",
            errBad.toString(Charsets.UTF_8).trim(),
        )

        // O registro deve conter somente o código válido emitido (cabeçalho + 1 linha).
        val csvLines = Files.readAllLines(File(dir, KeyVault.REGISTER_FILE).toPath(), Charsets.UTF_8)
        assertEquals(2, csvLines.size)
        assertEquals(KeyVault.CSV_HEADER, csvLines[0])
        assertTrue(csvLines[1].contains(formatted))
        assertTrue(csvLines[1].endsWith(",$token"))
    }

    private fun assertPrivateMaterialAbsent(output: String, pkBytes: ByteArray, scalarHex: String) {
        assertFalse(output.contains(Base64.getEncoder().encodeToString(pkBytes)))
        assertFalse(output.contains(Base64.getUrlEncoder().withoutPadding().encodeToString(pkBytes)))
        assertFalse(output.contains(pkBytes.joinToString("") { "%02x".format(it) }, ignoreCase = true))
        assertFalse(output.contains(scalarHex, ignoreCase = true))
        assertFalse(output.contains(String(pkBytes, Charsets.ISO_8859_1)))
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun joseToDer(signature: ByteArray): ByteArray {
        fun integer(offset: Int): ByteArray {
            var first = offset
            while (first < offset + 31 && signature[first] == 0.toByte()) first++
            val value = signature.copyOfRange(first, offset + 32)
            val positive = if (value[0].toInt() and 0x80 != 0) byteArrayOf(0) + value else value
            return byteArrayOf(0x02, positive.size.toByte()) + positive
        }
        val values = integer(0) + integer(32)
        return byteArrayOf(0x30, values.size.toByte()) + values
    }
}

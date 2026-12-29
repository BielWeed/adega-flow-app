package com.barberflow.licensetool

import com.barberflow.licensing.DeviceCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.io.RandomAccessFile
import com.sun.nio.file.ExtendedOpenOption
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipalNotFoundException
import java.util.EnumSet
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.nio.channels.FileChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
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
        vault.record(code2, lic2, "tok.dois.sig", cliente = "Barbearia do João")

        val rows = readCsv(File(dir, KeyVault.REGISTER_FILE))
        assertEquals(3, rows.size)
        assertEquals(
            listOf("data", "cliente", "codigo_aparelho", "license_id", "codigo_ativacao", "tipo", "vence"),
            rows[0],
        )
        assertEquals("data,cliente,codigo_aparelho,license_id,codigo_ativacao,tipo,vence", KeyVault.CSV_HEADER)

        assertEquals(7, rows[1].size)
        Instant.parse(rows[1][0])
        assertEquals(listOf("", code1, lic1, "tok.um.sig", "permanente", ""), rows[1].drop(1))

        assertEquals(7, rows[2].size)
        Instant.parse(rows[2][0])
        assertEquals(listOf("Barbearia do João", code2, lic2, "tok.dois.sig", "permanente", ""), rows[2].drop(1))
    }

    @Test
    fun vault_recordWritesBomOnlyOnceSoExcelReadsAccents() {
        val dir = File(tempFolder.root, "cofre-bom")
        val vault = KeyVault(dir)
        repeat(3) { vault.record("CODIGO", "lic-$it", "tok.$it.sig", cliente = "José") }

        val bytes = File(dir, KeyVault.REGISTER_FILE).readBytes()
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOfRange(0, 3))
        val text = String(bytes, Charsets.UTF_8)
        assertEquals("BOM só no começo do arquivo", 1, text.count { it == '\uFEFF' })
        assertEquals(4, readCsv(File(dir, KeyVault.REGISTER_FILE)).size)
    }

    @Test
    fun vault_recordEscapesCsvCorrectly() {
        val dir = File(tempFolder.root, "cofre-csv")
        val vault = KeyVault(dir)
        vault.record("CODIGO-1", "lic-1", "tok.1.sig", cliente = "Silva, Barbearia Centro")
        vault.record("CODIGO-2", "lic-2", "tok.2.sig", cliente = "Zé \"Tesoura\" & Cia")
        vault.record("CODIGO-3", "lic-3", "tok.3.sig", cliente = "linha um\nlinha dois\r\nlinha tres")
        vault.record("CODIGO-4", "lic-4", "tok.4.sig", cliente = "  ")

        val raw = File(dir, KeyVault.REGISTER_FILE).readText(Charsets.UTF_8)
        assertTrue(raw.contains(",\"Silva, Barbearia Centro\","))
        assertTrue(raw.contains(",\"Zé \"\"Tesoura\"\" & Cia\","))

        val rows = readCsv(File(dir, KeyVault.REGISTER_FILE))
        assertEquals("cabeçalho + 4 registros, uma linha cada", 5, rows.size)
        for (row in rows) assertEquals(7, row.size)
        assertEquals("Silva, Barbearia Centro", rows[1][1])
        assertEquals("Zé \"Tesoura\" & Cia", rows[2][1])
        assertEquals("linha um linha dois linha tres", rows[3][1])
        assertEquals("", rows[4][1])
        assertEquals("tok.4.sig", rows[4][4])
    }

    @Test
    fun vault_loadWithoutKeyExplainsInPlainPortuguese() {
        val dir = File(tempFolder.root, "cofre-vazio")
        val error = assertThrows(IllegalStateException::class.java) { KeyVault(dir).load() }
        assertTrue(error.message!!.contains("chave de venda", ignoreCase = true))
        assertTrue(error.message!!.contains("pen drive", ignoreCase = true))
        assertFalse("load não pode criar a pasta nem arquivos", dir.exists())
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
            args = arrayOf("gerar", lenientCode, "--cliente", "Barbearia Teste, Centro", "--pasta", dir.absolutePath),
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
        val valid = Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initVerify(publicKey)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            verify(sig)
        }
        assertTrue(valid)
        val claims = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
        assertTrue("o token fica preso ao aparelho do código digitado", claims.contains("\"deviceId\":\"$deviceId\""))
        assertFalse("a chave privada nunca aparece na saída", outOk.toString(Charsets.UTF_8).contains(
            Base64.getEncoder().encodeToString(File(dir, KeyVault.PRIVATE_KEY_FILE).readBytes()),
        ))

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
            "Código do aparelho inválido. Peça para o cliente copiar de novo em Instalação > Ativação.",
            errBad.toString(Charsets.UTF_8).trim(),
        )

        // O registro deve conter somente o código válido emitido (cabeçalho + 1 linha), com cliente.
        val rows = readCsv(File(dir, KeyVault.REGISTER_FILE))
        assertEquals(2, rows.size)
        assertEquals(listOf("Barbearia Teste, Centro", formatted), rows[1].subList(1, 3))
        assertEquals(token, rows[1][4])
        assertEquals(UUID.fromString(rows[1][3]).toString(), rows[1][3])
    }

    @Test
    fun cli_gerar_acceptsCodeSplitIntoSeveralArguments() {
        // O .bat pode entregar o código entre aspas; digitado à mão no terminal ele vira vários argumentos.
        val dir = File(tempFolder.root, "cofre-cli-varios")
        KeyVault(dir).create("bf-venda-cli")
        val formatted = DeviceCode.format(DeviceCode.deviceIdFor("0123456789abcdef", "com.barberflow.app"))

        val out = ByteArrayOutputStream()
        val code = runCli(
            args = arrayOf("gerar", *formatted.split('-').toTypedArray(), "--pasta", dir.absolutePath),
            out = PrintStream(out, true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
        )
        assertEquals(0, code)
        assertEquals(3, out.toString(Charsets.UTF_8).trim().split('.').size)
    }

    @Test
    fun cli_gerar_withoutKeyFailsClearlyAndWritesNothing() {
        val dir = File(tempFolder.root, "cofre-cli-sem-chave")
        val formatted = DeviceCode.format(UUID(1L, 2L))
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = runCli(
            args = arrayOf("gerar", formatted, "--pasta", dir.absolutePath),
            out = PrintStream(out, true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
        )
        assertEquals(1, code)
        assertEquals("", out.toString(Charsets.UTF_8))
        assertTrue(err.toString(Charsets.UTF_8).contains("chave de venda", ignoreCase = true))
        assertFalse("sem chave nada é criado", dir.exists())
    }

    @Test
    fun cli_gerar_clienteWithoutValueIsRejected() {
        val dir = File(tempFolder.root, "cofre-cli-cliente")
        KeyVault(dir).create("bf-venda-cli")
        val formatted = DeviceCode.format(UUID(1L, 2L))
        val err = ByteArrayOutputStream()
        val code = runCli(
            args = arrayOf("gerar", formatted, "--cliente", "--pasta", dir.absolutePath),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
        )
        assertEquals(1, code)
        assertFalse("nenhum registro gravado", File(dir, KeyVault.REGISTER_FILE).exists())
    }

    private val registerLockedMessage =
        "O arquivo registro.csv está aberto em outro programa (ex.: Excel). Feche-o e tente de novo."

    @Test
    fun cli_gerar_registerLockedByExcelEmitsNoCode() {
        // Excel abre o .csv sem permitir outra gravação (NOSHARE_WRITE). Só dá para reproduzir no Windows.
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val dir = File(tempFolder.root, "cofre-cli-excel")
        KeyVault(dir).create("bf-venda-cli")
        val formatted = DeviceCode.format(UUID(1L, 2L))
        val register = File(dir, KeyVault.REGISTER_FILE)
        Files.writeString(register.toPath(), "\uFEFF${KeyVault.CSV_HEADER}\n", Charsets.UTF_8)
        val before = register.readBytes()

        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = Files.newByteChannel(
            register.toPath(),
            StandardOpenOption.READ,
            ExtendedOpenOption.NOSHARE_WRITE,
        ).use {
            runCli(
                args = arrayOf("gerar", formatted, "--pasta", dir.absolutePath),
                out = PrintStream(out, true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
            )
        }

        assertEquals(1, code)
        assertEquals("nenhum código pode sair se o registro não foi gravado", "", out.toString(Charsets.UTF_8))
        assertEquals(registerLockedMessage, err.toString(Charsets.UTF_8).trim())
        assertArrayEquals("o registro existente não muda", before, register.readBytes())

        // Fechado o Excel, a mesma chamada funciona e registra.
        val outAgain = ByteArrayOutputStream()
        val codeAgain = runCli(
            args = arrayOf("gerar", formatted, "--pasta", dir.absolutePath),
            out = PrintStream(outAgain, true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
        )
        assertEquals(0, codeAgain)
        assertEquals(2, readCsv(register).size)
    }

    @Test
    fun cli_gerar_registerNotWritableEmitsNoCode() {
        // Qualquer plataforma: registro.csv que não dá para abrir para gravação (aqui, uma pasta no lugar do arquivo).
        val dir = File(tempFolder.root, "cofre-cli-registro-pasta")
        KeyVault(dir).create("bf-venda-cli")
        File(dir, KeyVault.REGISTER_FILE).mkdirs()
        val formatted = DeviceCode.format(UUID(1L, 2L))

        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = runCli(
            args = arrayOf("gerar", formatted, "--pasta", dir.absolutePath),
            out = PrintStream(out, true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
        )

        assertEquals(1, code)
        assertEquals("", out.toString(Charsets.UTF_8))
        assertEquals(registerLockedMessage, err.toString(Charsets.UTF_8).trim())
    }

    @Test
    fun defaultVaultDir_pointsToAdegaFlowLicencasInsideDocuments() {
        val dir = defaultVaultDir()
        assertEquals("AdegaFlow-Licencas", dir.name)
        assertEquals("Documents", dir.parentFile?.name)
    }

    @Test
    fun vault_createRefusesWhenOnlyKidExists_andDeletesPrivateKeyWhenKidWriteFails() {
        val onlyKidDir = File(tempFolder.root, "cofre-so-kid").apply { mkdirs() }
        val existingKid = File(onlyKidDir, KeyVault.KID_FILE).apply { writeText("kid-existente", Charsets.UTF_8) }
        val err = assertThrows(IllegalStateException::class.java) {
            KeyVault(onlyKidDir).create("kid-novo")
        }
        assertTrue(err.message!!.contains("Já existe", ignoreCase = true))
        assertEquals("kid-existente", existingKid.readText(Charsets.UTF_8))
        assertFalse(File(onlyKidDir, KeyVault.PRIVATE_KEY_FILE).exists())

        val rollbackDir = File(tempFolder.root, "cofre-rollback-pk8")
        val failingVault = KeyVault(rollbackDir) { _, _ ->
            throw java.io.IOException("Falha simulada ao gravar chave-venda.kid")
        }
        assertThrows(java.io.IOException::class.java) {
            failingVault.create("kid-rollback")
        }
        assertFalse(
            "chave-venda.pk8 deve ser apagada se a gravação do .kid falhar",
            File(rollbackDir, KeyVault.PRIVATE_KEY_FILE).exists(),
        )
        assertFalse(File(rollbackDir, KeyVault.KID_FILE).exists())

        val raceDir = File(tempFolder.root, "cofre-race-suppressed")
        val raceVault = KeyVault(raceDir) { kidPath, _ ->
            Files.writeString(kidPath, "kid-vencedor", Charsets.UTF_8)
            val pkPath = File(raceDir, KeyVault.PRIVATE_KEY_FILE).toPath()
            Files.delete(pkPath)
            Files.createDirectory(pkPath)
            Files.writeString(pkPath.resolve("bloqueio"), "x", Charsets.UTF_8)
            throw FileAlreadyExistsException(kidPath.toString())
        }
        val raceErr = assertThrows(IllegalStateException::class.java) {
            raceVault.create("kid-perdedor")
        }
        assertTrue(raceErr.message!!.contains("Já existe uma chave de venda"))
        assertEquals(1, raceErr.suppressed.size)
        assertEquals("kid-vencedor", Files.readString(File(raceDir, KeyVault.KID_FILE).toPath(), Charsets.UTF_8))
    }

    @Test
    fun vault_recordCreatesRestrictedRegisterAndBackupAndPreservesExistingRegister() {
        val dir = File(tempFolder.root, "cofre-reg-permissoes").apply { mkdirs() }
        val views = dir.toPath().fileSystem.supportedFileAttributeViews()
        val isWindows = System.getProperty("os.name").startsWith("Windows")

        // Prepara a pasta existente com permissão aberta para provar que registro.csv não herda ACE ampla.
        if ("posix" in views) {
            Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        } else if (isWindows && "acl" in views) {
            val process = ProcessBuilder("icacls", dir.absolutePath, "/grant", "*S-1-1-0:(OI)(CI)(R)")
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            assertEquals("icacls falhou em $dir: $output", 0, process.waitFor())
        }

        val vault = KeyVault(dir)
        val register = File(dir, KeyVault.REGISTER_FILE)
        val backup = File(dir, KeyVault.REGISTER_BACKUP_FILE)

        // 1ª gravação: cria registro.csv com 0600 (POSIX) ou ACL owner-only com DELETE (Windows).
        vault.record("COD-1", "lic-1", "tok.1.sig", cliente = "Um", emitidoEm = Instant.parse("2026-12-28T12:00:00Z"))
        assertTrue(register.isFile)
        val afterFirst = register.readBytes()
        assertRestrictedRegisterFile(register)

        // 2ª gravação: cria registro.csv.bak também restrito contendo o estado anterior.
        vault.record("COD-2", "lic-2", "tok.2.sig", cliente = "Dois", emitidoEm = Instant.parse("2026-12-28T12:01:00Z"))
        assertTrue(backup.isFile)
        assertArrayEquals(afterFirst, backup.readBytes())
        assertRestrictedRegisterFile(register)
        assertRestrictedRegisterFile(backup)

        // registro.csv preexistente: preserva conteúdo e permissões existentes sem recriar.
        val existingDir = File(tempFolder.root, "cofre-reg-preexistente").apply { mkdirs() }
        val existingRegister = File(existingDir, KeyVault.REGISTER_FILE)
        val existingBytes = "\uFEFF${KeyVault.CSV_HEADER}\n2026-12-27T10:00:00Z,Antigo,COD-0,lic-0,tok.0.sig,permanente,\n"
            .toByteArray(Charsets.UTF_8)
        existingRegister.writeBytes(existingBytes)
        val posixBefore = if ("posix" in views) {
            Files.setPosixFilePermissions(existingRegister.toPath(), PosixFilePermissions.fromString("rw-r--r--"))
            PosixFilePermissions.toString(
                Files.getFileAttributeView(existingRegister.toPath(), PosixFileAttributeView::class.java)
                    .readAttributes().permissions(),
            )
        } else {
            null
        }
        val aclBefore = if ("posix" !in views && isWindows && "acl" in views) {
            val process = ProcessBuilder("icacls", existingRegister.absolutePath, "/grant", "*S-1-1-0:(R)")
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            assertEquals("icacls falhou em $existingRegister: $output", 0, process.waitFor())
            Files.getFileAttributeView(existingRegister.toPath(), AclFileAttributeView::class.java).acl.toList()
        } else {
            null
        }

        KeyVault(existingDir).record("COD-N", "lic-n", "tok.n.sig", cliente = "Novo", emitidoEm = Instant.parse("2026-12-28T12:02:00Z"))
        val updatedBytes = existingRegister.readBytes()
        assertTrue(updatedBytes.size > existingBytes.size)
        assertArrayEquals(existingBytes, updatedBytes.copyOfRange(0, existingBytes.size))
        assertArrayEquals(existingBytes, File(existingDir, KeyVault.REGISTER_BACKUP_FILE).readBytes())
        assertRestrictedRegisterFile(File(existingDir, KeyVault.REGISTER_BACKUP_FILE))
        if (posixBefore != null) {
            val posixAfter = PosixFilePermissions.toString(
                Files.getFileAttributeView(existingRegister.toPath(), PosixFileAttributeView::class.java)
                    .readAttributes().permissions(),
            )
            assertEquals("registro.csv preexistente não deve ter permissão alterada", posixBefore, posixAfter)
        }
        if (aclBefore != null) {
            val aclAfter = Files.getFileAttributeView(existingRegister.toPath(), AclFileAttributeView::class.java).acl
            assertEquals("registro.csv preexistente não deve ter ACL alterada", aclBefore, aclAfter)
        }
    }

    @Test
    fun vault_recordAndCliRefuseSymbolicLinkRegisterWithoutModifyingTarget() {
        val dir = File(tempFolder.root, "cofre-reg-symlink")
        KeyVault(dir).create("af-symlink-test")
        val targetDir = File(tempFolder.root, "alvo-symlink-externo").apply { mkdirs() }
        val target = File(targetDir, "alvo.csv")
        val initialBytes = "\uFEFF${KeyVault.CSV_HEADER}\n2026-12-27T12:00:00Z,Alvo,COD-0,lic-0,tok.0.sig,permanente,\n"
            .toByteArray(Charsets.UTF_8)
        target.writeBytes(initialBytes)

        val registerPath = File(dir, KeyVault.REGISTER_FILE).toPath()
        val created = try {
            Files.createSymbolicLink(registerPath, target.toPath())
            true
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: FileSystemException) {
            false
        }
        Assume.assumeTrue("Ambiente não permite criar symlink", created)
        try {
            val formatted = DeviceCode.format(UUID(1L, 3L))
            val directErr = assertThrows(IllegalStateException::class.java) {
                KeyVault(dir).record(formatted, "lic-1", "tok.1.sig", emitidoEm = Instant.parse("2026-12-28T12:00:00Z"))
            }
            assertTrue("erro deve citar link simbólico: ${directErr.message}", directErr.message!!.contains("link simbólico"))
            assertFalse("erro não pode vazar nome do alvo: ${directErr.message}", directErr.message!!.contains("alvo.csv"))
            assertFalse("erro não pode vazar pasta do cofre: ${directErr.message}", directErr.message!!.contains("cofre-reg-symlink"))
            assertArrayEquals(initialBytes, target.readBytes())

            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runCli(
                args = arrayOf("gerar", formatted, "--pasta", dir.absolutePath),
                out = PrintStream(out, true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
            )
            val errText = err.toString(Charsets.UTF_8)
            assertEquals(1, code)
            assertEquals("", out.toString(Charsets.UTF_8))
            assertTrue("CLI deve citar link simbólico: $errText", errText.contains("link simbólico"))
            assertFalse("CLI não deve culpar Excel: $errText", errText.contains("Excel"))
            assertFalse("CLI não deve culpar registro aberto: $errText", errText.contains("está aberto em outro programa"))
            assertFalse("CLI não deve vazar alvo: $errText", errText.contains("alvo.csv"))
            assertFalse("CLI não deve vazar pasta: $errText", errText.contains("cofre-reg-symlink"))
            assertTrue(Files.isSymbolicLink(registerPath))
            assertArrayEquals(initialBytes, target.readBytes())
        } finally {
            Files.deleteIfExists(registerPath)
        }
    }

    @Test
    fun vault_recordWithWriterRefusesSymlinkAndDanglingSymlinkWithoutCallingWriter() {
        val dir = File(tempFolder.root, "cofre-writer-sym").apply { mkdirs() }
        val targetDir = File(tempFolder.root, "alvo-writer-sym").apply { mkdirs() }
        val target = File(targetDir, "alvo-writer.csv")
        val initialBytes = "\uFEFF${KeyVault.CSV_HEADER}\n2026-12-27T12:00:00Z,Alvo,COD-0,lic-0,tok.0.sig,permanente,\n"
            .toByteArray(Charsets.UTF_8)
        target.writeBytes(initialBytes)

        val registerPath = File(dir, KeyVault.REGISTER_FILE).toPath()
        val created = try {
            Files.createSymbolicLink(registerPath, target.toPath())
            true
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: FileSystemException) {
            false
        }
        Assume.assumeTrue("Ambiente não permite criar symlink", created)
        try {
            var writerCalled = false
            val err = assertThrows(IllegalStateException::class.java) {
                KeyVault(dir).recordWithWriter(
                    deviceCode = "COD-1",
                    licenseId = "lic-1",
                    token = "tok.1.sig",
                    emitidoEm = Instant.parse("2026-12-28T12:00:00Z"),
                ) { _, _ ->
                    writerCalled = true
                }
            }
            assertFalse("writeBuffer não pode ser chamado para symlink", writerCalled)
            assertTrue("erro deve citar link simbólico: ${err.message}", err.message!!.contains("link simbólico"))
            assertFalse("erro não pode vazar nome do alvo: ${err.message}", err.message!!.contains("alvo-writer.csv"))
            assertFalse("erro não pode vazar pasta do cofre: ${err.message}", err.message!!.contains("cofre-writer-sym"))
            assertTrue(Files.isSymbolicLink(registerPath))
            assertArrayEquals(initialBytes, target.readBytes())
        } finally {
            Files.deleteIfExists(registerPath)
        }

        val missingTarget = File(targetDir, "inexistente-writer.csv").toPath()
        Files.createSymbolicLink(registerPath, missingTarget)
        try {
            var writerCalled = false
            val err = assertThrows(IllegalStateException::class.java) {
                KeyVault(dir).recordWithWriter(
                    deviceCode = "COD-2",
                    licenseId = "lic-2",
                    token = "tok.2.sig",
                    emitidoEm = Instant.parse("2026-12-28T12:00:00Z"),
                ) { _, _ ->
                    writerCalled = true
                }
            }
            assertFalse("writeBuffer não pode ser chamado para symlink quebrado", writerCalled)
            assertTrue("erro deve citar link simbólico: ${err.message}", err.message!!.contains("link simbólico"))
            assertTrue(Files.isSymbolicLink(registerPath))
            assertFalse("alvo inexistente não pode ser criado", Files.exists(missingTarget, LinkOption.NOFOLLOW_LINKS))
        } finally {
            Files.deleteIfExists(registerPath)
        }
    }

    @Test
    fun vault_recordWithWriterRefusesDirectoryAndWindowsJunctionWithoutCallingWriter() {
        val dirAsReg = File(tempFolder.root, "cofre-writer-dir").apply { mkdirs() }
        val regDir = File(dirAsReg, KeyVault.REGISTER_FILE).apply { mkdirs() }
        var dirWriterCalled = false
        assertThrows(FileSystemException::class.java) {
            KeyVault(dirAsReg).recordWithWriter(
                deviceCode = "COD-DIR",
                licenseId = "lic-dir",
                token = "tok.dir.sig",
                emitidoEm = Instant.parse("2026-12-28T12:00:00Z"),
            ) { _, _ ->
                dirWriterCalled = true
            }
        }
        assertFalse("writeBuffer não pode ser chamado para diretório", dirWriterCalled)
        assertTrue(Files.isDirectory(regDir.toPath(), LinkOption.NOFOLLOW_LINKS))

        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val juncDir = File(tempFolder.root, "cofre-writer-junc")
        KeyVault(juncDir).create("af-junc-writer")
        val targetDir = File(tempFolder.root, "alvo-writer-junc").apply { mkdirs() }
        val sentinel = File(targetDir, "intacto.txt").apply { writeText("ok", Charsets.UTF_8) }
        val registerPath = File(juncDir, KeyVault.REGISTER_FILE).toPath()
        createNtfsJunction(registerPath, targetDir.toPath())
        try {
            var writerCalled = false
            assertThrows(FileSystemException::class.java) {
                KeyVault(juncDir).recordWithWriter(
                    deviceCode = "COD-JUNC",
                    licenseId = "lic-junc",
                    token = "tok.junc.sig",
                    emitidoEm = Instant.parse("2026-12-28T12:00:00Z"),
                ) { _, _ ->
                    writerCalled = true
                }
            }
            assertFalse("writeBuffer não pode ser chamado para junction NTFS", writerCalled)
            assertTrue(Files.exists(registerPath, LinkOption.NOFOLLOW_LINKS))
            assertEquals("ok", sentinel.readText(Charsets.UTF_8))
            assertEquals(listOf("intacto.txt"), targetDir.list()?.toList())

            val formatted = DeviceCode.format(UUID(1L, 4L))
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runCli(
                args = arrayOf("gerar", formatted, "--pasta", juncDir.absolutePath),
                out = PrintStream(out, true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
            )
            assertEquals(1, code)
            assertEquals("", out.toString(Charsets.UTF_8))
            assertEquals("ok", sentinel.readText(Charsets.UTF_8))
            assertEquals(listOf("intacto.txt"), targetDir.list()?.toList())
        } finally {
            Files.deleteIfExists(registerPath)
        }
    }

    private fun assertRestrictedRegisterFile(file: File) {
        val views = file.toPath().fileSystem.supportedFileAttributeViews()
        if ("posix" in views) {
            val perms = Files.getFileAttributeView(file.toPath(), PosixFileAttributeView::class.java)
                ?.readAttributes()?.permissions()
            assertEquals("rw-------", PosixFilePermissions.toString(perms))
        } else if (System.getProperty("os.name").startsWith("Windows") && "acl" in views) {
            val allPerms = EnumSet.allOf(AclEntryPermission::class.java)
            val view = Files.getFileAttributeView(file.toPath(), AclFileAttributeView::class.java)
            val currentUser = System.getProperty("user.name")?.takeIf { it.isNotBlank() }?.let {
                try {
                    file.toPath().fileSystem.userPrincipalLookupService.lookupPrincipalByName(it)
                } catch (_: UserPrincipalNotFoundException) {
                    null
                }
            }
            val allowed = setOfNotNull(view.owner, currentUser)
            assertTrue("ACL de ${file.name} não pode ficar vazia", view.acl.isNotEmpty())
            assertTrue(
                "ACL de ${file.name} só pode permitir owner/usuário corrente com controle total: ${view.acl}",
                view.acl.all {
                    it.type() == AclEntryType.ALLOW &&
                        it.principal() in allowed &&
                        it.permissions().containsAll(allPerms)
                },
            )
        }
    }

    private fun createNtfsJunction(junction: Path, target: Path) {
        val process = ProcessBuilder("cmd", "/c", "mklink", "/J", junction.toString(), target.toString())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertEquals("mklink /J falhou ($junction -> $target): $output", 0, process.waitFor())
    }

    @Test
    fun vault_recordNeutralizesCsvFormulaInjectionEvenAfterSpacesOrInvisibleChars() {
        val dir = File(tempFolder.root, "cofre-formula")
        val vault = KeyVault(dir)
        val cases = listOf(
            "=1+1" to "'=1+1",
            "+SUM(A1:A2)" to "'+SUM(A1:A2)",
            "-2+3" to "'-2+3",
            "@CMD|' /C calc'!A0" to "'@CMD|' /C calc'!A0",
            "\u200B=1+1" to "'\u200B=1+1",
            // kotlin.text.trim() remove NBSP (\u00A0) e espaço ASCII na ponta antes de csvCell.
            "\u00A0+5511999999999" to "'+5511999999999",
            "\u200B\u00A0+5511999999999" to "'\u200B\u00A0+5511999999999",
            " \uFEFF@SUM(A1)" to "'\uFEFF@SUM(A1)",
            "\u200B\t=1+1" to "'\u200B\t=1+1",
            "\u200B\r=1+1" to "'\u200B =1+1",
            "\u200B\u000B=1+1" to "'\u200B =1+1",
            "\u200B\u000C=1+1" to "'\u200B =1+1",
            "\u200B\u001C=1+1" to "'\u200B=1+1",
            "=a,\"b\"" to "'=a,\"b\"",
        )
        cases.forEachIndexed { idx, (rawClient, _) ->
            vault.record("COD-$idx", "lic-$idx", "tok.$idx.sig", cliente = rawClient)
        }
        val rows = readCsv(File(dir, KeyVault.REGISTER_FILE))
        assertEquals(cases.size + 1, rows.size)
        cases.forEachIndexed { idx, (rawClient, expected) ->
            assertEquals("cliente=$rawClient", expected, rows[idx + 1][1])
        }
    }

    @Test
    fun vault_recordConcurrentThreadsWriteSingleHeaderAndAllRows() {
        val dir = File(tempFolder.root, "cofre-concorrente")
        val vault = KeyVault(dir)
        val threads = 8
        val perThread = 10
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        try {
            repeat(threads) { t ->
                pool.submit {
                    ready.countDown()
                    try {
                        go.await(5, TimeUnit.SECONDS)
                        repeat(perThread) { i ->
                            vault.record("COD-$t-$i", "lic-$t-$i", "tok.$t.$i.sig", cliente = "Cliente $t-$i")
                        }
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("erros concorrentes: $errors", errors.isEmpty())
        val register = File(dir, KeyVault.REGISTER_FILE)
        val text = register.readText(Charsets.UTF_8)
        assertEquals("cabeçalho único", 1, text.lines().count { it.removePrefix("\uFEFF") == KeyVault.CSV_HEADER })
        assertEquals("BOM único", 1, text.count { it == '\uFEFF' })
        assertEquals(1 + threads * perThread, readCsv(register).size)
    }

    @Test
    fun vault_recordHandlesOverlappingFileLockAsIoException() {
        val dir = File(tempFolder.root, "cofre-overlap-lock")
        val vault = KeyVault(dir)
        Files.createDirectories(dir.toPath())
        val register = File(dir, KeyVault.REGISTER_FILE)
        FileChannel.open(
            register.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            channel.lock().use {
                assertThrows(java.io.IOException::class.java) {
                    vault.record("COD", "lic", "tok.a.sig", cliente = "Teste")
                }
            }
        }
    }

    @Test
    fun vault_recordRollbackTruncatesBackToOriginalSizeOnWriteOrForceFailure() {
        // Caso 1: arquivo vazio -> erro no meio da escrita trunca de volta para 0 bytes.
        val emptyDir = File(tempFolder.root, "cofre-rollback-vazio").apply { mkdirs() }
        val emptyTarget = File(emptyDir, KeyVault.REGISTER_FILE)
        FileChannel.open(
            emptyTarget.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            val error = assertThrows(IOException::class.java) {
                KeyVault.appendWithRollback(channel, originalSize = 0L, payload = "cabecalho\nlinha\n") { ch, _ ->
                    ch.write(ByteBuffer.wrap("parcial-sem-quebra".toByteArray(Charsets.UTF_8)))
                    throw IOException("disco cheio")
                }
            }
            assertEquals("disco cheio", error.message)
        }
        assertEquals(0L, emptyTarget.length())

        // Após rollback para 0 bytes, a próxima gravação escreve BOM + cabeçalho + linha íntegra.
        KeyVault(emptyDir).record("COD-OK", "lic-ok", "tok.ok.sig", cliente = "Ana")
        val recoveredRows = readCsv(emptyTarget)
        assertEquals(2, recoveredRows.size)
        assertEquals(KeyVault.CSV_HEADER.split(','), recoveredRows[0])
        assertEquals("Ana", recoveredRows[1][1])

        // Caso 2: arquivo já existente -> erro na escrita ou no force preserva os bytes anteriores.
        val existing = File(tempFolder.root, "rollback-existing.csv")
        val initialContent = "\uFEFF${KeyVault.CSV_HEADER}\n2026-12-01T00:00:00Z,Ana,COD,lic,tok,permanente,\n"
        existing.writeText(initialContent, Charsets.UTF_8)
        val initialBytes = existing.readBytes()

        FileChannel.open(existing.toPath(), StandardOpenOption.WRITE).use { channel ->
            val originalSize = channel.size()
            assertEquals(initialBytes.size.toLong(), originalSize)
            val writeError = assertThrows(IOException::class.java) {
                KeyVault.appendWithRollback(channel, originalSize = originalSize, payload = "linha-nova\n") { ch, _ ->
                    ch.write(ByteBuffer.wrap("linha-parcial".toByteArray(Charsets.UTF_8)))
                    throw IOException("falha na escrita")
                }
            }
            assertEquals("falha na escrita", writeError.message)
        }
        assertArrayEquals(initialBytes, existing.readBytes())

        FileChannel.open(existing.toPath(), StandardOpenOption.WRITE).use { channel ->
            val originalSize = channel.size()
            val forceError = assertThrows(IOException::class.java) {
                KeyVault.appendWithRollback(channel, originalSize = originalSize, payload = "linha-nova\n") { ch, buf ->
                    while (buf.hasRemaining()) ch.write(buf)
                    throw IOException("falha no force")
                }
            }
            assertEquals("falha no force", forceError.message)
        }
        assertArrayEquals(initialBytes, existing.readBytes())

        // Caso 3: se o próprio rollback falhar, a exceção original é preservada com suppressed.
        val closedTarget = File(tempFolder.root, "rollback-closed.csv")
        FileChannel.open(
            closedTarget.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            val originalError = assertThrows(IOException::class.java) {
                KeyVault.appendWithRollback(channel, originalSize = 0L, payload = "linha\n") { ch, _ ->
                    ch.close()
                    throw IOException("erro original")
                }
            }
            assertEquals("erro original", originalError.message)
            assertTrue("erro do rollback deve ir em suppressed", originalError.suppressed.isNotEmpty())
        }
    }

    @Test
    fun vault_loadEnforcesSizeLimitsAndStripsBomFromKid() {
        val dir = File(tempFolder.root, "cofre-limites")
        val vault = KeyVault(dir)
        vault.create("af-venda-limites")

        val pkFile = File(dir, KeyVault.PRIVATE_KEY_FILE)
        val kidFile = File(dir, KeyVault.KID_FILE)
        val validPkBytes = pkFile.readBytes()

        // BOM no início de chave-venda.kid não contamina o kid.
        kidFile.writeText("\uFEFFaf-venda-limites\n", Charsets.UTF_8)
        assertEquals("af-venda-limites", vault.load().first)

        // .pk8 acima de 64 KiB é recusado antes de carregar inteiro em memória.
        RandomAccessFile(pkFile, "rw").use { it.setLength(KeyVault.MAX_PRIVATE_KEY_FILE_BYTES + 1L) }
        val pkError = assertThrows(IllegalStateException::class.java) { vault.load() }
        assertTrue(pkError.message!!.contains("tamanho máximo", ignoreCase = true))

        // Restaura .pk8 e testa .kid acima de 64 KiB.
        pkFile.writeBytes(validPkBytes)
        RandomAccessFile(kidFile, "rw").use { it.setLength(KeyVault.MAX_KID_FILE_BYTES + 1L) }
        assertThrows(IllegalStateException::class.java) { vault.load() }
    }

    @Test
    fun cli_parser_rejectsDuplicateFlagsAndPastaSwallowingNextFlag() {
        val dir = File(tempFolder.root, "cofre-flags")
        KeyVault(dir).create("af-venda-flags")
        val otherDir = File(tempFolder.root, "cofre-flags-b")
        val formatted = DeviceCode.format(UUID(1L, 2L))

        val cases = listOf(
            arrayOf("gerar", formatted, "--pasta", "--teste") to "--pasta",
            arrayOf("gerar", formatted, "--pasta", "   ") to "--pasta",
            arrayOf("gerar", formatted, "--pasta") to "--pasta",
            arrayOf("gerar", formatted, "--pasta", dir.absolutePath, "--pasta", otherDir.absolutePath) to "mais de uma vez",
            arrayOf("gerar", formatted, "--pasta", dir.absolutePath, "--pasta=${otherDir.absolutePath}") to "mais de uma vez",
            arrayOf("gerar", formatted, "--meses", "1", "--meses", "6", "--pasta", dir.absolutePath) to "mais de uma vez",
            arrayOf("gerar", formatted, "--meses", "1", "--meses=3", "--pasta", dir.absolutePath) to "mais de uma vez",
            arrayOf("gerar", formatted, "--teste", "--dias", "7", "--dias", "30", "--pasta", dir.absolutePath) to "mais de uma vez",
            arrayOf("gerar", formatted, "--cliente", "A", "--cliente", "B", "--pasta", dir.absolutePath) to "mais de uma vez",
            arrayOf("gerar", formatted, "--teste", "--teste", "--pasta", dir.absolutePath) to "mais de uma vez",
            arrayOf(
                "atualizacao-manifesto",
                "--apk", "a",
                "--metadata", "b",
                "--url", "https://a.example/x.apk",
                "--url", "https://b.example/y.apk",
                "--primeira",
                "--saida", "s",
                "--pasta", dir.absolutePath,
            ) to "mais de uma vez",
        )

        for ((args, expectedHint) in cases) {
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runCli(
                args = args,
                out = PrintStream(out, true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
            )
            assertEquals("args=${args.joinToString(" ")}", 1, code)
            assertEquals("stdout deve ficar vazio para ${args.joinToString(" ")}", "", out.toString(Charsets.UTF_8))
            assertTrue(
                "esperava '$expectedHint' em stderr para ${args.joinToString(" ")}, veio: ${err.toString(Charsets.UTF_8)}",
                err.toString(Charsets.UTF_8).contains(expectedHint, ignoreCase = true),
            )
        }
        assertFalse("nenhum registro pode ser criado", File(dir, KeyVault.REGISTER_FILE).exists())
        assertFalse("nenhuma pasta alternativa deve ser criada", otherDir.exists())
    }

    @Test
    fun vault_recordHandlesLegacyMissingNewlineCrLfAndEmptyFiles() {
        // Caso 1: arquivo legado sem '\n' ou '\r' final insere '\n' antes da nova linha (sem colar nem duplicar cabeçalho/BOM).
        val noNewlineDir = File(tempFolder.root, "cofre-sem-eol").apply { mkdirs() }
        val noNewlineFile = File(noNewlineDir, KeyVault.REGISTER_FILE)
        val legacyLine = "2026-12-01T00:00:00Z,Legado,COD-0,lic-0,tok.0.sig,permanente,"
        noNewlineFile.writeText("\uFEFF${KeyVault.CSV_HEADER}\n$legacyLine", Charsets.UTF_8)
        KeyVault(noNewlineDir).record("COD-1", "lic-1", "tok.1.sig", cliente = "Ana")
        val noNewlineText = noNewlineFile.readText(Charsets.UTF_8)
        assertEquals("BOM único", 1, noNewlineText.count { it == '\uFEFF' })
        assertEquals("cabeçalho único", 1, noNewlineText.lines().count { it.removePrefix("\uFEFF") == KeyVault.CSV_HEADER })
        assertTrue("insere \\n logo após a linha legada sem EOL", noNewlineText.contains("$legacyLine\n"))
        assertEquals(3, readCsv(noNewlineFile).size)
        assertEquals("Legado", readCsv(noNewlineFile)[1][1])
        assertEquals("Ana", readCsv(noNewlineFile)[2][1])

        // Caso 2: arquivo terminando em '\r' não ganha '\n' extra (evita linha em branco).
        val crDir = File(tempFolder.root, "cofre-cr").apply { mkdirs() }
        val crFile = File(crDir, KeyVault.REGISTER_FILE)
        val crPrefix = "\uFEFF${KeyVault.CSV_HEADER}\r$legacyLine\r".toByteArray(Charsets.UTF_8)
        crFile.writeBytes(crPrefix)
        KeyVault(crDir).record("COD-2", "lic-2", "tok.2.sig", cliente = "Bruno")
        val crAfter = crFile.readBytes()
        assertTrue(crAfter.copyOfRange(0, crPrefix.size).contentEquals(crPrefix))
        assertFalse("não deve inserir LF logo após CR", crAfter[crPrefix.size] == 0x0A.toByte())

        // Caso 3: arquivo terminando em '\n' não ganha '\n' extra.
        val lfDir = File(tempFolder.root, "cofre-lf").apply { mkdirs() }
        val lfFile = File(lfDir, KeyVault.REGISTER_FILE)
        val lfPrefix = "\uFEFF${KeyVault.CSV_HEADER}\n$legacyLine\n".toByteArray(Charsets.UTF_8)
        lfFile.writeBytes(lfPrefix)
        KeyVault(lfDir).record("COD-3", "lic-3", "tok.3.sig", cliente = "Carlos")
        val lfAfter = lfFile.readBytes()
        assertTrue(lfAfter.copyOfRange(0, lfPrefix.size).contentEquals(lfPrefix))
        assertFalse("não deve inserir LF extra após LF", lfAfter[lfPrefix.size] == 0x0A.toByte())

        // Caso 4: arquivo terminando em "\r\n" não ganha '\n' extra.
        val crlfDir = File(tempFolder.root, "cofre-crlf").apply { mkdirs() }
        val crlfFile = File(crlfDir, KeyVault.REGISTER_FILE)
        val crlfPrefix = "\uFEFF${KeyVault.CSV_HEADER}\r\n$legacyLine\r\n".toByteArray(Charsets.UTF_8)
        crlfFile.writeBytes(crlfPrefix)
        KeyVault(crlfDir).record("COD-4", "lic-4", "tok.4.sig", cliente = "Diego")
        val crlfAfter = crlfFile.readBytes()
        assertTrue(crlfAfter.copyOfRange(0, crlfPrefix.size).contentEquals(crlfPrefix))
        assertFalse("não deve inserir LF extra após CRLF", crlfAfter[crlfPrefix.size] == 0x0A.toByte())

        // Caso 5: arquivo preexistente vazio (0 bytes) recebe BOM + cabeçalho + linha.
        val emptyDir = File(tempFolder.root, "cofre-vazio-0").apply { mkdirs() }
        val emptyFile = File(emptyDir, KeyVault.REGISTER_FILE).apply { writeBytes(ByteArray(0)) }
        KeyVault(emptyDir).record("COD-5", "lic-5", "tok.5.sig", cliente = "Eva")
        val emptyRows = readCsv(emptyFile)
        assertEquals(2, emptyRows.size)
        assertEquals(KeyVault.CSV_HEADER.split(','), emptyRows[0])
        assertEquals("Eva", emptyRows[1][1])

        // Caso 6: concorrência em arquivo legado sem '\n' final preserva linha inicial e todas as novas linhas.
        val concDir = File(tempFolder.root, "cofre-conc-sem-eol").apply { mkdirs() }
        val concFile = File(concDir, KeyVault.REGISTER_FILE)
        concFile.writeText("\uFEFF${KeyVault.CSV_HEADER}\n$legacyLine", Charsets.UTF_8)
        val concVault = KeyVault(concDir)
        val threads = 8
        val perThread = 5
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        try {
            repeat(threads) { t ->
                pool.submit {
                    ready.countDown()
                    try {
                        go.await(5, TimeUnit.SECONDS)
                        repeat(perThread) { i ->
                            concVault.record("COD-$t-$i", "lic-$t-$i", "tok.$t.$i.sig", cliente = "Cli $t-$i")
                        }
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("erros concorrentes: $errors", errors.isEmpty())
        val concText = concFile.readText(Charsets.UTF_8)
        assertEquals("BOM único", 1, concText.count { it == '\uFEFF' })
        assertEquals("cabeçalho único", 1, concText.lines().count { it.removePrefix("\uFEFF") == KeyVault.CSV_HEADER })
        assertFalse("zero bytes NUL", concFile.readBytes().any { it == 0.toByte() })
        assertTrue("primeira nova linha não cola na linha legada", concText.contains("$legacyLine\n"))
        val concRows = readCsv(concFile)
        assertEquals(2 + threads * perThread, concRows.size)
        assertEquals("Legado", concRows[1][1])
    }

    /** Lê o CSV como o Excel lê: aspas duplas protegem vírgulas e quebras; "" é uma aspa; BOM é ignorado. */
    private fun readCsv(file: File): List<List<String>> {
        val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ',' -> { row.add(cell.toString()); cell.clear() }
                !quoted && ch == '\n' -> { row.add(cell.toString()); cell.clear(); rows.add(row); row = mutableListOf() }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        return rows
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
}

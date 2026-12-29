package com.barberflow.licensetool

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.io.RandomAccessFile
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateManifestToolTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val fixedNow: Instant = Instant.parse("2026-12-16T15:00:00Z")
    private val releaseUrl = "https://github.com/BielWeed/adega-flow/releases/download/v0.5.0/android-app-release.apk"

    private fun writeAgpMetadata(
        file: File,
        applicationId: String = "com.barberflow.app",
        versionCode: Int = 6,
        versionName: String = "0.5.0",
        outputFile: String = "android-app-release.apk",
    ): File {
        val json = """
            {
              "version": 3,
              "artifactType": {
                "type": "APK",
                "kind": "Directory"
              },
              "applicationId": "$applicationId",
              "variantName": "release",
              "elements": [
                {
                  "type": "SINGLE",
                  "filters": [],
                  "attributes": [],
                  "versionCode": $versionCode,
                  "versionName": "$versionName",
                  "outputFile": "$outputFile"
                }
              ],
              "elementType": "File",
              "minSdkVersionForDexing": 26
            }
        """.trimIndent()
        file.writeText(json, Charsets.UTF_8)
        return file
    }

    private fun writeFakeApk(file: File, content: ByteArray = "fake-apk-release-bytes-v6".toByteArray()): File {
        file.writeBytes(content)
        return file
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun updateVault_createWritesPairRefusesOverwriteAndNeverPrintsPrivate() {
        val dir = File(tempFolder.root, "cofre-update")
        val out1 = ByteArrayOutputStream()
        val err1 = ByteArrayOutputStream()

        val exit1 = runCli(
            args = arrayOf("atualizacao-chaves", "--pasta", dir.absolutePath),
            out = PrintStream(out1, true, Charsets.UTF_8),
            err = PrintStream(err1, true, Charsets.UTF_8),
        )

        assertEquals(0, exit1)
        assertEquals("", err1.toString(Charsets.UTF_8))

        val outLines = out1.toString(Charsets.UTF_8).trim().lines()
        assertEquals("atualizacao-chaves deve imprimir apenas a chave pública X.509 base64", 1, outLines.size)
        val publicBase64 = outLines[0]

        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicBase64)),
        ) as ECPublicKey
        requireP256(publicKey.params)

        val pkFile = File(dir, UpdateKeyVault.PRIVATE_KEY_FILE)
        val pubFile = File(dir, UpdateKeyVault.PUBLIC_KEY_FILE)
        assertTrue("chave-atualizacao.pk8 deve existir no cofre", pkFile.isFile)
        assertEquals("chave-atualizacao.pk8", pkFile.name)
        assertTrue("chave-atualizacao.pub deve existir no cofre", pubFile.isFile)
        assertEquals("chave-atualizacao.pub", pubFile.name)

        val pubContent = Files.readString(pubFile.toPath(), Charsets.UTF_8)
        assertEquals("chave-atualizacao.pub deve ter uma única linha com o SPKI base64", publicBase64, pubContent)
        assertFalse("chave-atualizacao.pub não deve conter quebras de linha", pubContent.contains('\n') || pubContent.contains('\r'))

        val vault = UpdateKeyVault(dir)
        val loadedPublic = vault.loadPublicKey()
        assertEquals(publicBase64, Base64.getEncoder().encodeToString(loadedPublic.encoded))

        val pkBytes = pkFile.readBytes()
        val loadedPrivate = vault.loadPrivateKey()
        val combined1 = out1.toString(Charsets.UTF_8) + "\n" + err1.toString(Charsets.UTF_8) + "\n" + pubContent
        assertPrivateMaterialAbsent(combined1, pkBytes, loadedPrivate.s.toString(16))

        // Recusa sobrescrever sem alterar os arquivos originais.
        val originalPkHash = MessageDigest.getInstance("SHA-256").digest(pkBytes)
        val out2 = ByteArrayOutputStream()
        val err2 = ByteArrayOutputStream()
        val exit2 = runCli(
            args = arrayOf("atualizacao-chaves", "--pasta", dir.absolutePath),
            out = PrintStream(out2, true, Charsets.UTF_8),
            err = PrintStream(err2, true, Charsets.UTF_8),
        )
        assertEquals(1, exit2)
        assertEquals("", out2.toString(Charsets.UTF_8))
        assertTrue(err2.toString(Charsets.UTF_8).contains("Já existe", ignoreCase = true))
        assertArrayEquals(originalPkHash, MessageDigest.getInstance("SHA-256").digest(pkFile.readBytes()))
        assertEquals(publicBase64, Files.readString(pubFile.toPath(), Charsets.UTF_8))
    }

    @Test
    fun updateVault_createRefusesWhenOnlyPk8OrOnlyPubExists() {
        // Quando só .pk8 existe: recusa sem criar .pub nem alterar .pk8.
        val onlyPkDir = File(tempFolder.root, "cofre-so-pk8").apply { mkdirs() }
        val existingPk = File(onlyPkDir, UpdateKeyVault.PRIVATE_KEY_FILE).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val missingPub = File(onlyPkDir, UpdateKeyVault.PUBLIC_KEY_FILE)

        val errPk = assertThrows(IllegalStateException::class.java) {
            UpdateKeyVault(onlyPkDir).create()
        }
        assertTrue(errPk.message!!.contains("Já existe", ignoreCase = true))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), existingPk.readBytes())
        assertFalse("não deve criar .pub quando .pk8 já existe", missingPub.exists())

        // Quando só .pub existe: recusa sem criar .pk8 nem alterar .pub.
        val onlyPubDir = File(tempFolder.root, "cofre-so-pub").apply { mkdirs() }
        val existingPub = File(onlyPubDir, UpdateKeyVault.PUBLIC_KEY_FILE).apply { writeText("conteudo-existente", Charsets.UTF_8) }
        val missingPk = File(onlyPubDir, UpdateKeyVault.PRIVATE_KEY_FILE)

        val errPub = assertThrows(IllegalStateException::class.java) {
            UpdateKeyVault(onlyPubDir).create()
        }
        assertTrue(errPub.message!!.contains("Já existe", ignoreCase = true))
        assertEquals("conteudo-existente", existingPub.readText(Charsets.UTF_8))
        assertFalse("não deve criar .pk8 quando .pub já existe", missingPk.exists())
    }

    @Test
    fun updateVault_createDeletesPk8WhenWritingPubFails() {
        val dir = File(tempFolder.root, "cofre-rollback")
        val vault = UpdateKeyVault(dir) { _, _ ->
            throw IOException("Falha simulada ao gravar chave-atualizacao.pub")
        }

        assertThrows(IOException::class.java) {
            vault.create()
        }

        assertFalse(
            "chave-atualizacao.pk8 recém-criada deve ser apagada se a escrita do .pub falhar",
            File(dir, UpdateKeyVault.PRIVATE_KEY_FILE).exists(),
        )
        assertFalse(File(dir, UpdateKeyVault.PUBLIC_KEY_FILE).exists())
    }

    @Test
    fun updateVault_createPreservesCleanupSuppressedWhenPk8DeleteFailsAfterExists() {
        val dir = File(tempFolder.root, "cofre-race-suppressed")
        val vault = UpdateKeyVault(dir) { pubPath, _ ->
            Files.writeString(pubPath, "chave-publica-vencedora", Charsets.UTF_8)
            val pkPath = File(dir, UpdateKeyVault.PRIVATE_KEY_FILE).toPath()
            Files.delete(pkPath)
            Files.createDirectory(pkPath)
            Files.writeString(pkPath.resolve("bloqueio"), "x", Charsets.UTF_8)
            throw FileAlreadyExistsException(pubPath.toString())
        }

        val err = assertThrows(IllegalStateException::class.java) {
            vault.create()
        }

        assertTrue(err.message!!.contains("Já existe uma chave de atualização"))
        assertEquals(1, err.suppressed.size)
        assertTrue(
            "esperava DirectoryNotEmptyException como suppressed, veio ${err.suppressed[0]}",
            err.suppressed[0] is DirectoryNotEmptyException,
        )
        assertEquals(
            "chave-publica-vencedora",
            Files.readString(File(dir, UpdateKeyVault.PUBLIC_KEY_FILE).toPath(), Charsets.UTF_8),
        )
    }

    @Test
    fun updateVault_loadPublicKeyRejectsMismatchedPairAndInvalidPub() {
        val dirA = File(tempFolder.root, "cofre-par-a")
        val dirB = File(tempFolder.root, "cofre-par-b")
        UpdateKeyVault(dirA).create()
        val publicB = UpdateKeyVault(dirB).create()

        // Substitui o .pub de A pelo .pub de B (par trocado).
        File(dirA, UpdateKeyVault.PUBLIC_KEY_FILE).writeText(publicB, Charsets.UTF_8)

        val mismatchError = assertThrows(IllegalStateException::class.java) {
            UpdateKeyVault(dirA).loadPublicKey()
        }
        assertTrue(
            "mensagem esperada para par trocado, veio: ${mismatchError.message}",
            mismatchError.message!!.contains("A chave pública não corresponde à privada desta pasta"),
        )

        // CLI também recusa o par trocado e não cria manifesto.
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val metadata = writeAgpMetadata(File(tempFolder.root, "output-metadata.json"))
        val output = File(tempFolder.root, "manifest-par-trocado.json")
        val err = ByteArrayOutputStream()
        val exitCode = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--saida", output.absolutePath,
                "--pasta", dirA.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(1, exitCode)
        assertTrue(err.toString(Charsets.UTF_8).contains("A chave pública não corresponde à privada desta pasta"))
        assertFalse(output.exists())

        // .pub com outra curva (P-384) é recusado.
        val p384Pub = Base64.getEncoder().encodeToString(
            KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp384r1"))
            }.generateKeyPair().public.encoded,
        )
        File(dirA, UpdateKeyVault.PUBLIC_KEY_FILE).writeText(p384Pub, Charsets.UTF_8)
        assertThrows(IllegalStateException::class.java) {
            UpdateKeyVault(dirA).loadPublicKey()
        }

        // .pub ausente é recusado com erro claro.
        assertTrue(File(dirA, UpdateKeyVault.PUBLIC_KEY_FILE).delete())
        val missingError = assertThrows(IllegalStateException::class.java) {
            UpdateKeyVault(dirA).loadPublicKey()
        }
        assertTrue(missingError.message!!.contains("chave-atualizacao.pub"))
    }

    @Test
    fun cli_atualizacaoManifesto_readsAgpMetadataComputesSha256SignsAndSelfVerifies() {
        val dir = File(tempFolder.root, "cofre-manifesto")
        val publicBase64 = UpdateKeyVault(dir).create()
        val apkBytes = "barber-flow-release-0.5.0".toByteArray(Charsets.UTF_8)
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"), apkBytes)
        val metadata = writeAgpMetadata(File(tempFolder.root, "output-metadata.json"), versionCode = 6, versionName = "0.5.0")
        val output = File(tempFolder.root, "saida/manifest.json")

        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val exitCode = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--saida", output.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(out, true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
            clock = { fixedNow },
        )

        assertEquals("erro inesperado: ${err.toString(Charsets.UTF_8)}", 0, exitCode)
        assertEquals("", err.toString(Charsets.UTF_8))
        assertTrue(output.isFile)

        val envelopeText = Files.readString(output.toPath(), Charsets.UTF_8)
        val verified = UpdateManifestValidator.verifyEnvelope(
            envelope = envelopeText,
            expectedPackageName = "com.barberflow.app",
            publicKeyBase64 = publicBase64,
            nowMs = fixedNow.toEpochMilli(),
        )

        val expectedIssuedAt = fixedNow.toEpochMilli() - UpdateManifestValidator.DAY_MS
        val expectedExpiresAt = expectedIssuedAt + 120L * UpdateManifestValidator.DAY_MS
        assertEquals("com.barberflow.app", verified.packageName)
        assertEquals(6, verified.versionCode)
        assertEquals("0.5.0", verified.versionName)
        assertEquals(expectedIssuedAt, verified.issuedAt)
        assertEquals(expectedExpiresAt, verified.expiresAt)
        assertEquals(releaseUrl, verified.downloadUrl)
        assertEquals(sha256Hex(apkBytes), verified.sha256)

        // Confere também a assinatura ASN.1 DER diretamente com a pública X.509.
        val outer = SimpleJson.parseObject(envelopeText)
        assertEquals(setOf("payload", "signature"), outer.keys)
        val payloadBytes = Base64.getDecoder().decode(outer["payload"] as String)
        val signatureBytes = Base64.getDecoder().decode(outer["signature"] as String)
        val pubKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicBase64)))
        val sigOk = Signature.getInstance("SHA256withECDSA").run {
            initVerify(pubKey)
            update(payloadBytes)
            verify(signatureBytes)
        }
        assertTrue(sigOk)

        // Chave privada nunca aparece na saída nem no manifesto.
        val pkBytes = File(dir, UpdateKeyVault.PRIVATE_KEY_FILE).readBytes()
        val loadedPrivate = UpdateKeyVault(dir).loadPrivateKey()
        assertPrivateMaterialAbsent(out.toString(Charsets.UTF_8) + "\n" + envelopeText, pkBytes, loadedPrivate.s.toString(16))
    }

    @Test
    fun cli_atualizacaoManifesto_accepts180DaysAndRejectsOver180Days() {
        val dir = File(tempFolder.root, "cofre-dias")
        val publicBase64 = UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val metadata = writeAgpMetadata(File(tempFolder.root, "output-metadata.json"))

        // 180 dias exatos: aceito.
        val okOut = File(tempFolder.root, "ok-180.json")
        val okCode = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--dias", "180",
                "--primeira",
                "--saida", okOut.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(0, okCode)
        val verified = UpdateManifestValidator.verifyEnvelope(
            envelope = Files.readString(okOut.toPath(), Charsets.UTF_8),
            expectedPackageName = "com.barberflow.app",
            publicKeyBase64 = publicBase64,
            nowMs = fixedNow.toEpochMilli(),
        )
        assertEquals(180L * UpdateManifestValidator.DAY_MS, verified.expiresAt - verified.issuedAt)

        // > 180 dias, <= 1 dia, sinal, zero à esquerda, espaço ou dígito não ASCII: recusado e não grava arquivo.
        for ((index, badDays) in listOf("181", "365", "1", "0", "-10", "abc", "+7", "07", "007", " 7", "7 ", "７").withIndex()) {
            val badOut = File(tempFolder.root, "bad-$index.json")
            val err = ByteArrayOutputStream()
            val badCode = runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", metadata.absolutePath,
                    "--url", releaseUrl,
                    "--dias", badDays,
                    "--primeira",
                    "--saida", badOut.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
                clock = { fixedNow },
            )
            assertEquals("esperava recusa para --dias $badDays", 1, badCode)
            assertFalse("não pode criar arquivo para --dias $badDays", badOut.exists())
            assertTrue(err.toString(Charsets.UTF_8).isNotBlank())
        }
    }

    @Test
    fun cli_atualizacaoManifesto_rejectsNonIncreasingVersionAgainstPreviousAndAcceptsHigher() {
        val dir = File(tempFolder.root, "cofre-anterior")
        UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), versionCode = 6, versionName = "0.5.0")
        val manifestV6 = File(tempFolder.root, "manifest.json")

        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", manifestV6.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        val originalV6Bytes = manifestV6.readBytes()

        // Mesma versão (6 vs 6): recusada, sem alterar o arquivo.
        val errEqual = ByteArrayOutputStream()
        val codeEqual = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta6.absolutePath,
                "--url", releaseUrl,
                "--anterior", manifestV6.absolutePath,
                "--saida", manifestV6.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errEqual, true, Charsets.UTF_8),
            clock = { fixedNow.plusSeconds(1) },
        )
        assertEquals(1, codeEqual)
        assertTrue(errEqual.toString(Charsets.UTF_8).contains("maior", ignoreCase = true))
        assertArrayEquals(originalV6Bytes, manifestV6.readBytes())

        // Versão menor (5 vs 6): recusada.
        val meta5 = writeAgpMetadata(File(tempFolder.root, "meta-5.json"), versionCode = 5, versionName = "0.4.0")
        val outLower = File(tempFolder.root, "manifest-v5.json")
        val codeLower = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta5.absolutePath,
                "--url", releaseUrl,
                "--anterior", manifestV6.absolutePath,
                "--saida", outLower.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            clock = { fixedNow.plusSeconds(1) },
        )
        assertEquals(1, codeLower)
        assertFalse(outLower.exists())

        // Versão maior (7 vs 6), inclusive gravando sobre o mesmo caminho de --anterior: aceita.
        val meta7 = writeAgpMetadata(File(tempFolder.root, "meta-7.json"), versionCode = 7, versionName = "0.6.0")
        val codeHigher = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior", manifestV6.absolutePath,
                "--saida", manifestV6.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            clock = { fixedNow.plusSeconds(1) },
        )
        assertEquals(0, codeHigher)
        assertEquals(
            7,
            UpdateManifestValidator.readVersionCodeFromManifest(Files.readString(manifestV6.toPath(), Charsets.UTF_8)),
        )
    }

    @Test
    fun cli_atualizacaoManifesto_rejectsInvalidUrlAndMissingVaultKey() {
        val dir = File(tempFolder.root, "cofre-sem-chave")
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val metadata = writeAgpMetadata(File(tempFolder.root, "output-metadata.json"))
        val output = File(tempFolder.root, "out.json")

        // Sem chave de atualização no cofre.
        val errNoKey = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", metadata.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", output.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errNoKey, true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        assertTrue(errNoKey.toString(Charsets.UTF_8).contains("chave-atualizacao.pk8"))
        assertFalse(output.exists())

        // Com chave, mas URL insegura (HTTP).
        UpdateKeyVault(dir).create()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", metadata.absolutePath,
                    "--url", "http://github.com/BielWeed/adega-flow/releases/download/v0.5.0/app.apk",
                    "--primeira",
                    "--saida", output.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        assertFalse(output.exists())
    }

    @Test
    fun cli_atualizacaoManifesto_validatesExpectedPublicKeyOption() {
        val dir = File(tempFolder.root, "cofre-chave-esperada")
        val publicBase64 = UpdateKeyVault(dir).create()
        val otherPublicBase64 = UpdateKeyVault(File(tempFolder.root, "cofre-outra-chave")).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val metadata = writeAgpMetadata(File(tempFolder.root, "output-metadata.json"))

        // Chave igual (com espaço e com =): aceita.
        val okOut1 = File(tempFolder.root, "ok-chave-1.json")
        val okCode1 = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--chave-publica", publicBase64,
                "--saida", okOut1.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(0, okCode1)
        assertTrue(okOut1.isFile)

        val okOut2 = File(tempFolder.root, "ok-chave-2.json")
        val okCode2 = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--chave-publica=$publicBase64",
                "--saida", okOut2.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(0, okCode2)
        assertTrue(okOut2.isFile)

        // Chave diferente: recusada sem gravar arquivo.
        val badOut = File(tempFolder.root, "bad-chave.json")
        val errDiff = ByteArrayOutputStream()
        val badCode = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--chave-publica", otherPublicBase64,
                "--saida", badOut.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errDiff, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(1, badCode)
        assertTrue(errDiff.toString(Charsets.UTF_8).contains("--chave-publica"))
        assertFalse(badOut.exists())
    }

    @Test
    fun cli_atualizacaoManifesto_rejectsMetadataFromAnotherDirectory() {
        val dir = File(tempFolder.root, "cofre-outra-pasta")
        UpdateKeyVault(dir).create()
        val apkDir = File(tempFolder.root, "pasta-apk").apply { mkdirs() }
        val metaDir = File(tempFolder.root, "pasta-meta").apply { mkdirs() }
        val apk = writeFakeApk(File(apkDir, "android-app-release.apk"))
        val metadata = writeAgpMetadata(File(metaDir, "output-metadata.json"), outputFile = "android-app-release.apk")
        val output = File(tempFolder.root, "manifest-outra-pasta.json")

        val err = ByteArrayOutputStream()
        val exitCode = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--saida", output.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
            clock = { fixedNow },
        )

        assertEquals(1, exitCode)
        assertTrue(
            "mensagem esperada mencionando mesma pasta, veio: ${err.toString(Charsets.UTF_8)}",
            err.toString(Charsets.UTF_8).contains("mesma pasta", ignoreCase = true),
        )
        assertFalse(output.exists())
    }

    @Test
    fun cli_atualizacaoManifesto_rejectsMetadataWithDifferentApkName() {
        val dir = File(tempFolder.root, "cofre-outro-nome")
        UpdateKeyVault(dir).create()
        val releaseDir = File(tempFolder.root, "release-out").apply { mkdirs() }
        val apk = writeFakeApk(File(releaseDir, "barber-flow-debug.apk"))
        val metadata = writeAgpMetadata(
            File(releaseDir, "output-metadata.json"),
            outputFile = "android-app-release.apk",
        )
        val output = File(tempFolder.root, "manifest-outro-nome.json")

        val err = ByteArrayOutputStream()
        val exitCode = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--saida", output.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
            clock = { fixedNow },
        )

        assertEquals(1, exitCode)
        val errText = err.toString(Charsets.UTF_8)
        assertTrue("erro deve citar o nome no metadata, veio: $errText", errText.contains("android-app-release.apk"))
        assertTrue("erro deve citar o nome do APK informado, veio: $errText", errText.contains("barber-flow-debug.apk"))
        assertFalse(output.exists())
    }

    @Test
    fun validator_rejectsTamperedSignatureAndExpiredWindow() {
        val dir = File(tempFolder.root, "cofre-validador")
        val publicBase64 = UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val metadata = writeAgpMetadata(File(tempFolder.root, "output-metadata.json"))
        val output = File(tempFolder.root, "manifest.json")

        val published = UpdateManifestPublisher(UpdateKeyVault(dir), clock = { fixedNow }).publish(
            UpdateManifestRequest(
                apkFile = apk,
                metadataFile = metadata,
                downloadUrl = releaseUrl,
                outputFile = output,
                validityDays = 30,
                firstPublication = true,
            ),
        )
        val raw = Files.readString(output.toPath(), Charsets.UTF_8)

        // Expirado no relógio.
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.verifyEnvelope(
                envelope = raw,
                expectedPackageName = "com.barberflow.app",
                publicKeyBase64 = publicBase64,
                nowMs = published.payload.expiresAt,
            )
        }

        // Assinatura adulterada.
        val outer = SimpleJson.parseObject(raw)
        val tampered = """{"payload":${SimpleJson.escapeString(outer["payload"] as String)},"signature":${SimpleJson.escapeString(Base64.getEncoder().encodeToString(ByteArray(70)))}}"""
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.verifyEnvelope(
                envelope = tampered,
                expectedPackageName = "com.barberflow.app",
                publicKeyBase64 = publicBase64,
                nowMs = fixedNow.toEpochMilli(),
            )
        }
    }

    @Test
    fun cli_atualizacaoManifesto_requiresReferenceOrPrimeira_andRejectsCombinations() {
        val dir = File(tempFolder.root, "cofre-primeira")
        UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val existingOut = File(tempFolder.root, "saida-existente.json").apply {
            writeText("manifesto-intacto", Charsets.UTF_8)
        }
        val originalOutBytes = existingOut.readBytes()

        // Sem --anterior, sem --canal e sem --primeira: recusa dizendo o que passar e não altera --saida.
        val errMissing = ByteArrayOutputStream()
        val codeMissing = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta6.absolutePath,
                "--url", releaseUrl,
                "--saida", existingOut.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errMissing, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(1, codeMissing)
        val missingMsg = errMissing.toString(Charsets.UTF_8)
        assertTrue("erro deve citar --anterior: $missingMsg", missingMsg.contains("--anterior"))
        assertTrue("erro deve citar --canal: $missingMsg", missingMsg.contains("--canal"))
        assertTrue("erro deve citar --primeira: $missingMsg", missingMsg.contains("--primeira"))
        assertArrayEquals(originalOutBytes, existingOut.readBytes())

        // Com --primeira: passa.
        val firstManifest = File(tempFolder.root, "primeiro.json")
        val errFirst = ByteArrayOutputStream()
        val codeFirst = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta6.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--saida", firstManifest.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errFirst, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals("erro inesperado com --primeira: ${errFirst.toString(Charsets.UTF_8)}", 0, codeFirst)
        assertTrue(firstManifest.isFile)

        // --primeira junto com --anterior ou --canal (com espaço ou =): recusa sem alterar --saida.
        val badCombos = listOf(
            arrayOf("--primeira", "--anterior", firstManifest.absolutePath),
            arrayOf("--primeira", "--canal", firstManifest.absolutePath),
            arrayOf("--primeira", "--canal=${firstManifest.absolutePath}"),
            arrayOf("--primeira", "--anterior", firstManifest.absolutePath, "--canal", firstManifest.absolutePath),
        )
        for (extra in badCombos) {
            val errCombo = ByteArrayOutputStream()
            val codeCombo = runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    *extra,
                    "--saida", existingOut.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errCombo, true, Charsets.UTF_8),
                clock = { fixedNow.plusSeconds(10) },
            )
            assertEquals("esperava recusa para ${extra.joinToString(" ")}", 1, codeCombo)
            assertTrue(errCombo.toString(Charsets.UTF_8).contains("--primeira"))
            assertArrayEquals(originalOutBytes, existingOut.readBytes())
        }

        // --canal sem valor / --canal= vazio recusam; --canal e --primeira recusam em outros comandos.
        val errEmptyCanal = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf("atualizacao-manifesto", "--canal="),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errEmptyCanal, true, Charsets.UTF_8),
            ),
        )
        assertTrue(errEmptyCanal.toString(Charsets.UTF_8).contains("--canal="))
        val pastaVazia = File(tempFolder.root, "cofre-sem-chave")
        val errChaves = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf("atualizacao-chaves", "--primeira", "--pasta", pastaVazia.absolutePath),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errChaves, true, Charsets.UTF_8),
            ),
        )
        assertTrue(errChaves.toString(Charsets.UTF_8), errChaves.toString(Charsets.UTF_8).contains("Uso: atualizacao-chaves"))
        assertFalse(File(pastaVazia, UpdateKeyVault.PRIVATE_KEY_FILE).exists())
        assertEquals(
            1,
            runCli(
                args = arrayOf("gerar", "--canal", firstManifest.absolutePath, "--pasta", dir.absolutePath),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            ),
        )

        // Texto de ajuda menciona --anterior, --canal e --primeira.
        val helpErr = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = emptyArray(),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(helpErr, true, Charsets.UTF_8),
            ),
        )
        val helpText = helpErr.toString(Charsets.UTF_8)
        assertTrue(helpText.contains("--anterior"))
        assertTrue(helpText.contains("--canal"))
        assertTrue(helpText.contains("--primeira"))
    }

    @Test
    fun cli_atualizacaoManifesto_anterior_rejectsEqualOrOlderIssuedAtBeforeSigningAndAcceptsNewer() {
        val dir = File(tempFolder.root, "cofre-carimbo-anterior")
        val publicBase64 = UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val meta7 = writeAgpMetadata(File(tempFolder.root, "meta-7.json"), applicationId = "com.adegaflow.app", versionCode = 7, versionName = "0.6.0")
        val manifestFile = File(tempFolder.root, "manifest.json")

        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", manifestFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        val originalBytes = manifestFile.readBytes()

        // Carimbo igual (mesmo relógio): recusa, mostra os dois horários e causa provável, e preserva --saida (= --anterior).
        val errEqual = ByteArrayOutputStream()
        val codeEqual = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior", manifestFile.absolutePath,
                "--saida", manifestFile.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errEqual, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(1, codeEqual)
        val equalMsg = errEqual.toString(Charsets.UTF_8)
        assertTrue("deve mostrar horário legível: $equalMsg", equalMsg.contains("2026-12-15T15:00:00Z"))
        assertTrue("deve mostrar horário em Brasília: $equalMsg", equalMsg.contains("15/12/2026 12:00:00"))
        assertTrue("deve explicar causa provável (relógio): $equalMsg", equalMsg.contains("relógio do computador atrasado", ignoreCase = true))
        assertTrue("deve explicar causa provável (assinado antes): $equalMsg", equalMsg.contains("já foi ao ar", ignoreCase = true))
        assertTrue("deve citar relógio adiantado antes: $equalMsg", equalMsg.contains("adiantado numa publicação anterior"))
        assertArrayEquals(originalBytes, manifestFile.readBytes())

        // Carimbo menor (relógio atrasado em 60s): recusa mostrando os dois horários, sem estragar --saida.
        val errOlder = ByteArrayOutputStream()
        val codeOlder = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior=${manifestFile.absolutePath}",
                "--saida", manifestFile.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errOlder, true, Charsets.UTF_8),
            clock = { fixedNow.minusSeconds(60) },
        )
        assertEquals(1, codeOlder)
        val olderMsg = errOlder.toString(Charsets.UTF_8)
        assertTrue("deve mostrar o horário novo: $olderMsg", olderMsg.contains("2026-12-15T14:59:00Z"))
        assertTrue("deve mostrar o horário do anterior: $olderMsg", olderMsg.contains("2026-12-15T15:00:00Z"))
        assertArrayEquals(originalBytes, manifestFile.readBytes())

        // Chave é carregada antes de confiar em --anterior (para verificar a assinatura ECDSA):
        // com cofre vazio, recusa pedindo chave-atualizacao.pk8 e preserva --saida.
        val emptyVault = File(tempFolder.root, "cofre-vazio-carimbo")
        val errBeforeSign = ByteArrayOutputStream()
        val codeBeforeSign = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior", manifestFile.absolutePath,
                "--saida", manifestFile.absolutePath,
                "--pasta", emptyVault.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errBeforeSign, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        assertEquals(1, codeBeforeSign)
        val beforeSignMsg = errBeforeSign.toString(Charsets.UTF_8)
        assertTrue("deve carregar e exigir a chave antes de ler --anterior: $beforeSignMsg", beforeSignMsg.contains("chave-atualizacao.pk8"))
        assertArrayEquals(originalBytes, manifestFile.readBytes())

        // Carimbo maior (1 ms depois): passa e atualiza o arquivo.
        val newerClock = fixedNow.plusMillis(1)
        val errNewer = ByteArrayOutputStream()
        val codeNewer = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior", manifestFile.absolutePath,
                "--saida", manifestFile.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errNewer, true, Charsets.UTF_8),
            clock = { newerClock },
        )
        assertEquals("erro inesperado: ${errNewer.toString(Charsets.UTF_8)}", 0, codeNewer)
        val verified = UpdateManifestValidator.verifyEnvelope(
            envelope = Files.readString(manifestFile.toPath(), Charsets.UTF_8),
            expectedPackageName = "com.adegaflow.app",
            publicKeyBase64 = publicBase64,
            nowMs = newerClock.toEpochMilli(),
        )
        assertEquals(7, verified.versionCode)
        assertEquals(newerClock.toEpochMilli() - UpdateManifestValidator.DAY_MS, verified.issuedAt)
    }

    @Test
    fun cli_atualizacaoManifesto_canal_allowsLowerVersionCodeAndChecksIssuedAtWithBothSyntaxes() {
        val dir = File(tempFolder.root, "cofre-canal")
        val publicBase64 = UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val meta5 = writeAgpMetadata(File(tempFolder.root, "meta-5.json"), applicationId = "com.adegaflow.app", versionCode = 5, versionName = "0.4.9")
        val meta4 = writeAgpMetadata(File(tempFolder.root, "meta-4.json"), applicationId = "com.adegaflow.app", versionCode = 4, versionName = "0.4.8")
        val channelFile = File(tempFolder.root, "canal-manifest.json")

        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", channelFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        val originalBytes = channelFile.readBytes()

        // Carimbo igual com --canal: recusa e mantém --saida (= --canal) idêntico byte a byte.
        val errEqual = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta5.absolutePath,
                    "--url", releaseUrl,
                    "--canal", channelFile.absolutePath,
                    "--saida", channelFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errEqual, true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        assertTrue(errEqual.toString(Charsets.UTF_8).contains("manifesto do canal"))
        assertTrue(errEqual.toString(Charsets.UTF_8).contains("2026-12-15T15:00:00Z"))
        assertArrayEquals(originalBytes, channelFile.readBytes())

        // Carimbo menor com --canal=<arquivo>: recusa e mantém --saida idêntico byte a byte.
        val errOlder = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta5.absolutePath,
                    "--url", releaseUrl,
                    "--canal=${channelFile.absolutePath}",
                    "--saida", channelFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errOlder, true, Charsets.UTF_8),
                clock = { fixedNow.minusSeconds(30) },
            ),
        )
        val olderMsg = errOlder.toString(Charsets.UTF_8)
        assertTrue(olderMsg.contains("2026-12-15T14:59:30Z"))
        assertTrue(olderMsg.contains("2026-12-15T15:00:00Z"))
        assertArrayEquals(originalBytes, channelFile.readBytes())

        // Chave é carregada antes de ler --canal (para verificar a assinatura ECDSA):
        // com cofre vazio, recusa pedindo chave-atualizacao.pk8 e preserva --saida.
        val errBeforeKey = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta5.absolutePath,
                    "--url", releaseUrl,
                    "--canal", channelFile.absolutePath,
                    "--saida", channelFile.absolutePath,
                    "--pasta", File(tempFolder.root, "cofre-vazio-canal").absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errBeforeKey, true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        val beforeKeyMsg = errBeforeKey.toString(Charsets.UTF_8)
        assertTrue("deve exigir a chave antes de ler --canal: $beforeKeyMsg", beforeKeyMsg.contains("chave-atualizacao.pk8"))
        assertArrayEquals(originalBytes, channelFile.readBytes())

        // Retirada: versionCode menor (5 < 6) com carimbo maior usando --canal=<arquivo> passa.
        val t1 = fixedNow.plusSeconds(1)
        val errRollbackEq = ByteArrayOutputStream()
        val codeRollbackEq = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta5.absolutePath,
                "--url", releaseUrl,
                "--canal=${channelFile.absolutePath}",
                "--saida", channelFile.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errRollbackEq, true, Charsets.UTF_8),
            clock = { t1 },
        )
        assertEquals("erro inesperado: ${errRollbackEq.toString(Charsets.UTF_8)}", 0, codeRollbackEq)
        val verifiedV5 = UpdateManifestValidator.verifyEnvelope(
            envelope = Files.readString(channelFile.toPath(), Charsets.UTF_8),
            expectedPackageName = "com.adegaflow.app",
            publicKeyBase64 = publicBase64,
            nowMs = t1.toEpochMilli(),
        )
        assertEquals(5, verifiedV5.versionCode)
        assertEquals(t1.toEpochMilli() - UpdateManifestValidator.DAY_MS, verifiedV5.issuedAt)

        // Retirada com --canal <arquivo> (separado por espaço) também passa.
        val t2 = fixedNow.plusSeconds(2)
        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta4.absolutePath,
                    "--url", releaseUrl,
                    "--canal", channelFile.absolutePath,
                    "--saida", channelFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { t2 },
            ),
        )
        assertEquals(4, UpdateManifestValidator.readVersionCodeFromManifest(Files.readString(channelFile.toPath(), Charsets.UTF_8)))
    }

    @Test
    fun cli_atualizacaoManifesto_anteriorAndCanalTogether_enforcesBothChecks() {
        val dir = File(tempFolder.root, "cofre-ambos")
        UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val meta7 = writeAgpMetadata(File(tempFolder.root, "meta-7.json"), applicationId = "com.adegaflow.app", versionCode = 7, versionName = "0.6.0")
        val meta8 = writeAgpMetadata(File(tempFolder.root, "meta-8.json"), applicationId = "com.adegaflow.app", versionCode = 8, versionName = "0.7.0")
        val anteriorFile = File(tempFolder.root, "anterior-v6.json")
        val canalFile = File(tempFolder.root, "canal-v7.json")
        val outFile = File(tempFolder.root, "saida.json").apply { writeText("antes-dos-dois", Charsets.UTF_8) }
        val originalOutBytes = outFile.readBytes()

        // anterior = v6 em T0; canal = v7 em T0 + 10 min.
        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", anteriorFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta7.absolutePath,
                    "--url", releaseUrl,
                    "--anterior", anteriorFile.absolutePath,
                    "--saida", canalFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow.plusSeconds(600) },
            ),
        )

        // v8 em T0 + 5 min: passa no --anterior, mas falha no carimbo do --canal -> recusa e preserva --saida.
        val errCanal = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta8.absolutePath,
                    "--url", releaseUrl,
                    "--anterior", anteriorFile.absolutePath,
                    "--canal", canalFile.absolutePath,
                    "--saida", outFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errCanal, true, Charsets.UTF_8),
                clock = { fixedNow.plusSeconds(300) },
            ),
        )
        assertTrue(errCanal.toString(Charsets.UTF_8).contains("manifesto do canal"))
        assertArrayEquals(originalOutBytes, outFile.readBytes())

        // v6 em T0 + 15 min: passa no carimbo do --canal, mas falha no versionCode do --anterior -> recusa.
        val errAnterior = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--anterior", anteriorFile.absolutePath,
                    "--canal", canalFile.absolutePath,
                    "--saida", outFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errAnterior, true, Charsets.UTF_8),
                clock = { fixedNow.plusSeconds(900) },
            ),
        )
        assertTrue(errAnterior.toString(Charsets.UTF_8).contains("versão nova", ignoreCase = true))
        assertArrayEquals(originalOutBytes, outFile.readBytes())

        // v8 em T0 + 15 min: passa nas duas conferências.
        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta8.absolutePath,
                    "--url", releaseUrl,
                    "--anterior", anteriorFile.absolutePath,
                    "--canal", canalFile.absolutePath,
                    "--saida", outFile.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow.plusSeconds(900) },
            ),
        )
        assertEquals(8, UpdateManifestValidator.readVersionCodeFromManifest(Files.readString(outFile.toPath(), Charsets.UTF_8)))
    }

    @Test
    fun cli_atualizacaoManifesto_rejectsDifferentPackageAndInvalidIssuedAtWithoutTouchingOutput() {
        val dir = File(tempFolder.root, "cofre-invalidos")
        UpdateKeyVault(dir).create()
        val privateKey = UpdateKeyVault(dir).loadPrivateKey()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta7 = writeAgpMetadata(File(tempFolder.root, "meta-7.json"), applicationId = "com.adegaflow.app", versionCode = 7, versionName = "0.6.0")
        val validOldIssuedAt = fixedNow.minusSeconds(3600).toEpochMilli() - UpdateManifestValidator.DAY_MS

        // Pacote diferente em --canal e em --anterior: recusa e mantém arquivo igual byte a byte.
        val otherPkgManifest = writeRawManifest(
            File(tempFolder.root, "outro-pacote.json"),
            """{"packageName":"com.outro.app","versionCode":6,"issuedAt":$validOldIssuedAt}""",
            privateKey,
        )
        val otherPkgBytes = otherPkgManifest.readBytes()
        for (flag in listOf("--canal", "--anterior")) {
            val errPkg = ByteArrayOutputStream()
            val codePkg = runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta7.absolutePath,
                    "--url", releaseUrl,
                    flag, otherPkgManifest.absolutePath,
                    "--saida", otherPkgManifest.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errPkg, true, Charsets.UTF_8),
                clock = { fixedNow },
            )
            assertEquals("esperava recusa por pacote diferente com $flag", 1, codePkg)
            assertTrue("erro deve citar outro aplicativo ($flag): ${errPkg.toString(Charsets.UTF_8)}", errPkg.toString(Charsets.UTF_8).contains("com.outro.app"))
            assertArrayEquals(otherPkgBytes, otherPkgManifest.readBytes())
        }

        // issuedAt ausente, não inteiro ou <= 0: recusa tanto em --canal quanto em --anterior, preservando --saida.
        val badPayloads = mapOf(
            "ausente" to """{"packageName":"com.adegaflow.app","versionCode":6}""",
            "string" to """{"packageName":"com.adegaflow.app","versionCode":6,"issuedAt":"$validOldIssuedAt"}""",
            "decimal" to """{"packageName":"com.adegaflow.app","versionCode":6,"issuedAt":1700000000000.5}""",
            "boolean" to """{"packageName":"com.adegaflow.app","versionCode":6,"issuedAt":true}""",
            "null" to """{"packageName":"com.adegaflow.app","versionCode":6,"issuedAt":null}""",
            "zero" to """{"packageName":"com.adegaflow.app","versionCode":6,"issuedAt":0}""",
            "negativo" to """{"packageName":"com.adegaflow.app","versionCode":6,"issuedAt":-1}""",
        )
        for ((caseName, payloadJson) in badPayloads) {
            val badFile = writeRawManifest(File(tempFolder.root, "bad-issuedAt-$caseName.json"), payloadJson, privateKey)
            val badBytes = badFile.readBytes()
            for (flag in listOf("--canal", "--anterior")) {
                val err = ByteArrayOutputStream()
                val code = runCli(
                    args = arrayOf(
                        "atualizacao-manifesto",
                        "--apk", apk.absolutePath,
                        "--metadata", meta7.absolutePath,
                        "--url", releaseUrl,
                        flag, badFile.absolutePath,
                        "--saida", badFile.absolutePath,
                        "--pasta", dir.absolutePath,
                    ),
                    out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                    err = PrintStream(err, true, Charsets.UTF_8),
                    clock = { fixedNow },
                )
                assertEquals("esperava recusa para issuedAt=$caseName com $flag", 1, code)
                assertTrue("stderr vazio para issuedAt=$caseName com $flag", err.toString(Charsets.UTF_8).contains("issuedAt"))
                assertArrayEquals("arquivo modificado na recusa ($caseName / $flag)", badBytes, badFile.readBytes())
            }
        }
    }

    @Test
    fun cli_atualizacaoManifesto_canal_reassinaMesmaVersaoVencidaERecusaCanalAusenteOuVazio() {
        val dir = File(tempFolder.root, "cofre-reassinar")
        val publicBase64 = UpdateKeyVault(dir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val canalFile = File(tempFolder.root, "canal-manifest.json")
        fun rodar(clockAt: Instant, saida: File, vararg extra: String): Pair<Int, String> {
            val err = ByteArrayOutputStream()
            val code = runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    *extra,
                    "--saida", saida.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
                clock = { clockAt },
            )
            return code to err.toString(Charsets.UTF_8)
        }

        assertEquals(0, rodar(fixedNow, canalFile, "--primeira").first)

        // Reassinar a MESMA versão, com o manifesto do canal já vencido: --canal aceita e o carimbo anda.
        val depoisDeVencer = fixedNow.plusSeconds(200L * 86_400L)
        val novo = File(tempFolder.root, "reassinado.json")
        val (codigo, erro) = rodar(depoisDeVencer, novo, "--canal", canalFile.absolutePath)
        assertEquals("erro inesperado: $erro", 0, codigo)
        val verificado = UpdateManifestValidator.verifyEnvelope(
            envelope = Files.readString(novo.toPath(), Charsets.UTF_8),
            expectedPackageName = "com.adegaflow.app",
            publicKeyBase64 = publicBase64,
            nowMs = depoisDeVencer.toEpochMilli(),
        )
        assertEquals(6, verificado.versionCode)
        assertEquals(depoisDeVencer.toEpochMilli() - UpdateManifestValidator.DAY_MS, verificado.issuedAt)

        // A mesma versão com --anterior continua recusada (é o motivo de reassinar ser com --canal).
        val (codigoAnterior, _) = rodar(depoisDeVencer, novo, "--anterior", canalFile.absolutePath)
        assertEquals(1, codigoAnterior)

        // Canal que não existe ou está vazio (clone que falhou): recusa e não cria a saída.
        val ausente = File(tempFolder.root, "nao-existe.json")
        val vazio = File(tempFolder.root, "vazio.json").apply { writeText("", Charsets.UTF_8) }
        for (referencia in listOf(ausente, vazio)) {
            val saida = File(tempFolder.root, "saida-${referencia.name}")
            val (code, _) = rodar(depoisDeVencer, saida, "--canal", referencia.absolutePath)
            assertEquals("esperava recusa com --canal ${referencia.name}", 1, code)
            assertFalse(saida.exists())
        }
    }

    @Test
    fun cli_atualizacao_exigePasta_semCairNoCofreDeVendas() {
        // O cofre padrao da ferramenta e' o de VENDAS. Aqui ele ja tem uma chave de atualizacao (errada):
        // sem a exigencia de --pasta, o manifesto sairia assinado por ela e nenhum aparelho o aceitaria.
        val cofreDeVendas = File(tempFolder.root, "AdegaFlow-Licencas")
        UpdateKeyVault(cofreDeVendas).create()
        val cofreLimpo = File(tempFolder.root, "vendas-sem-chave")
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val saida = File(tempFolder.root, "manifest.json")

        val errManifesto = ByteArrayOutputStream()
        val codigoManifesto = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta6.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--saida", saida.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errManifesto, true, Charsets.UTF_8),
            defaultDirProvider = { cofreDeVendas },
            clock = { fixedNow },
        )
        assertEquals(1, codigoManifesto)
        assertFalse(saida.exists())

        val errChaves = ByteArrayOutputStream()
        val codigoChaves = runCli(
            args = arrayOf("atualizacao-chaves"),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errChaves, true, Charsets.UTF_8),
            defaultDirProvider = { cofreLimpo },
        )
        assertEquals(1, codigoChaves)
        assertFalse(File(cofreLimpo, UpdateKeyVault.PRIVATE_KEY_FILE).exists())

        for (erro in listOf(errManifesto, errChaves)) {
            val msg = erro.toString(Charsets.UTF_8)
            assertTrue(msg, msg.contains("--pasta"))
            assertTrue(msg, msg.contains("AdegaFlow-Release"))
        }

        // Chave ausente: a mensagem aponta a pasta de publicacao e nao manda procurar no cofre de vendas.
        val errSemChave = ByteArrayOutputStream()
        assertEquals(
            1,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", saida.absolutePath,
                    "--pasta", File(tempFolder.root, "pasta-errada").absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(errSemChave, true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )
        val semChave = errSemChave.toString(Charsets.UTF_8)
        assertTrue(semChave, semChave.contains("AdegaFlow-Release"))
        assertFalse(semChave, semChave.contains("AdegaFlow-Licencas"))
    }

    @Test
    fun cli_atualizacaoManifesto_rejectsForgedOrOtherKeySignatureInPreviousAndChannel_andAcceptsExpiredPrevious() {
        val dir = File(tempFolder.root, "cofre-sig-ref")
        val publicBase64 = UpdateKeyVault(dir).create()
        val otherDir = File(tempFolder.root, "cofre-sig-outra")
        UpdateKeyVault(otherDir).create()
        val apk = writeFakeApk(File(tempFolder.root, "android-app-release.apk"))
        val meta6 = writeAgpMetadata(File(tempFolder.root, "meta-6.json"), applicationId = "com.adegaflow.app", versionCode = 6, versionName = "0.5.0")
        val meta7 = writeAgpMetadata(File(tempFolder.root, "meta-7.json"), applicationId = "com.adegaflow.app", versionCode = 7, versionName = "0.6.0")

        val validV6 = File(tempFolder.root, "v6.json")
        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", validV6.absolutePath,
                    "--pasta", dir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )

        val forged = writeRawManifest(
            File(tempFolder.root, "forjado.json"),
            """{"packageName":"com.adegaflow.app","versionCode":5,"issuedAt":${fixedNow.toEpochMilli() - UpdateManifestValidator.DAY_MS - 10_000L}}""",
        )
        val otherSigned = File(tempFolder.root, "outra-chave.json")
        assertEquals(
            0,
            runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", meta6.absolutePath,
                    "--url", releaseUrl,
                    "--primeira",
                    "--saida", otherSigned.absolutePath,
                    "--pasta", otherDir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                clock = { fixedNow },
            ),
        )

        for (badRef in listOf(forged, otherSigned)) {
            val out = File(tempFolder.root, "out-${badRef.name}").apply { writeText("intacto", Charsets.UTF_8) }
            for (flag in listOf("--anterior", "--canal")) {
                val err = ByteArrayOutputStream()
                val code = runCli(
                    args = arrayOf(
                        "atualizacao-manifesto",
                        "--apk", apk.absolutePath,
                        "--metadata", meta7.absolutePath,
                        "--url", releaseUrl,
                        flag, badRef.absolutePath,
                        "--saida", out.absolutePath,
                        "--pasta", dir.absolutePath,
                    ),
                    out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                    err = PrintStream(err, true, Charsets.UTF_8),
                    clock = { fixedNow.plusSeconds(60) },
                )
                assertEquals("esperava recusa para ${badRef.name} em $flag", 1, code)
                assertTrue("erro deve mencionar assinatura ECDSA: ${err.toString(Charsets.UTF_8)}", err.toString(Charsets.UTF_8).contains("Assinatura ECDSA"))
                assertEquals("intacto", out.readText(Charsets.UTF_8))
            }
        }

        // Manifesto --anterior já vencido, mas assinado pela mesma chave do cofre, deve ser aceito para versão maior.
        val afterExpiry = fixedNow.plusSeconds(200L * 86_400L)
        val outAfterExpiry = File(tempFolder.root, "v7-apos-vencer.json")
        val errExpired = ByteArrayOutputStream()
        val codeExpired = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior", validV6.absolutePath,
                "--saida", outAfterExpiry.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errExpired, true, Charsets.UTF_8),
            clock = { afterExpiry },
        )
        assertEquals("erro inesperado: ${errExpired.toString(Charsets.UTF_8)}", 0, codeExpired)
        val verified = UpdateManifestValidator.verifyEnvelope(
            envelope = Files.readString(outAfterExpiry.toPath(), Charsets.UTF_8),
            expectedPackageName = "com.adegaflow.app",
            publicKeyBase64 = publicBase64,
            nowMs = afterExpiry.toEpochMilli(),
        )
        assertEquals(7, verified.versionCode)

        // Relógio <= DAY_MS falha limpo (evita issuedAt <= 0L).
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestPublisher(UpdateKeyVault(dir), clock = { Instant.ofEpochMilli(UpdateManifestValidator.DAY_MS) }).publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = meta7,
                    downloadUrl = releaseUrl,
                    outputFile = File(tempFolder.root, "nao-criado.json"),
                    firstPublication = true,
                ),
            )
        }
    }

    @Test
    fun updateVaultAndPublisher_rejectOversizedKeyMetadataAndManifestFiles() {
        val dir = File(tempFolder.root, "cofre-teto-arquivos")
        val vault = UpdateKeyVault(dir)
        vault.create()
        val pkFile = File(dir, UpdateKeyVault.PRIVATE_KEY_FILE)
        val validPkBytes = pkFile.readBytes()

        RandomAccessFile(pkFile, "rw").use { it.setLength(KeyVault.MAX_PRIVATE_KEY_FILE_BYTES + 1L) }
        val pkErr = assertThrows(IllegalStateException::class.java) { vault.loadPrivateKey() }
        assertTrue(pkErr.message!!.contains("tamanho máximo", ignoreCase = true))
        pkFile.writeBytes(validPkBytes)

        val workDir = File(tempFolder.root, "pasta-teto-manifesto").apply { mkdirs() }
        val apk = writeFakeApk(File(workDir, "android-app-release.apk"))
        val validMeta = writeAgpMetadata(File(workDir, "output-metadata.json"))
        val hugeMetaDir = File(tempFolder.root, "pasta-teto-meta").apply { mkdirs() }
        val hugeMetaApk = writeFakeApk(File(hugeMetaDir, "android-app-release.apk"))
        val hugeMeta = File(hugeMetaDir, "output-metadata.json")
        RandomAccessFile(hugeMeta, "rw").use { it.setLength(UpdateManifestPublisher.MAX_METADATA_BYTES + 1L) }
        val publisher = UpdateManifestPublisher(vault, clock = { fixedNow })

        val metaErr = assertThrows(IllegalArgumentException::class.java) {
            publisher.readOutputMetadata(hugeMeta, hugeMetaApk)
        }
        assertTrue(metaErr.message!!.contains("tamanho máximo", ignoreCase = true))

        val hugeManifest = File(tempFolder.root, "huge-manifest.json")
        RandomAccessFile(hugeManifest, "rw").use { it.setLength(UpdateManifestPublisher.MAX_MANIFEST_FILE_BYTES + 1L) }

        val prevErr = assertThrows(IllegalArgumentException::class.java) {
            publisher.publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = validMeta,
                    downloadUrl = releaseUrl,
                    outputFile = File(tempFolder.root, "never-prev.json"),
                    previousManifestFile = hugeManifest,
                ),
            )
        }
        assertTrue(prevErr.message!!.contains("tamanho máximo", ignoreCase = true))

        val channelErr = assertThrows(IllegalArgumentException::class.java) {
            publisher.publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = validMeta,
                    downloadUrl = releaseUrl,
                    outputFile = File(tempFolder.root, "never-chan.json"),
                    channelManifestFile = hugeManifest,
                ),
            )
        }
        assertTrue(channelErr.message!!.contains("tamanho máximo", ignoreCase = true))
    }

    @Test
    fun validator_enforcesPayloadLimit8192SignatureLengthAndValidityBoundaries() {
        val dir = File(tempFolder.root, "cofre-limites-contrato")
        val vault = UpdateKeyVault(dir)
        val publicBase64 = vault.create()
        val privateKey = vault.loadPrivateKey()

        fun envelopeWith(payloadBytes: ByteArray, signatureBytes: ByteArray): String {
            val encoder = Base64.getEncoder()
            return """{"payload":"${encoder.encodeToString(payloadBytes)}","signature":"${encoder.encodeToString(signatureBytes)}"}"""
        }
        fun sign(payloadBytes: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(payloadBytes)
            sign()
        }
        fun payloadJson(issuedAt: Long = 1000L, expiresAt: Long = 2000L): String =
            """{"packageName":"com.barberflow.app","versionCode":2,"versionName":"0.2.0","issuedAt":$issuedAt,"expiresAt":$expiresAt,"downloadUrl":"$releaseUrl","sha256":"${"a".repeat(64)}"}"""

        val baseJson = payloadJson()
        val baseBytes = baseJson.toByteArray(Charsets.UTF_8)
        val maxPayload = baseJson + " ".repeat(UpdateManifestValidator.MAX_PAYLOAD_BYTES - baseBytes.size)
        val maxBytes = maxPayload.toByteArray(Charsets.UTF_8)
        assertEquals(UpdateManifestValidator.MAX_PAYLOAD_BYTES, maxBytes.size)
        val maxEnvelope = envelopeWith(maxBytes, sign(maxBytes))
        assertTrue(maxEnvelope.toByteArray(Charsets.UTF_8).size <= UpdateManifestValidator.MAX_ENVELOPE_BYTES)
        assertEquals(2, UpdateManifestValidator.verifyEnvelope(maxEnvelope, "com.barberflow.app", publicBase64, 1500L).versionCode)

        val oversizedBytes = (maxPayload + " ").toByteArray(Charsets.UTF_8)
        assertEquals(UpdateManifestValidator.MAX_PAYLOAD_BYTES + 1, oversizedBytes.size)
        val oversizedEnvelope = envelopeWith(oversizedBytes, sign(oversizedBytes))
        assertTrue(oversizedEnvelope.toByteArray(Charsets.UTF_8).size <= UpdateManifestValidator.MAX_ENVELOPE_BYTES)
        val verifySizeErr = assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.verifyEnvelope(oversizedEnvelope, "com.barberflow.app", publicBase64, 1500L)
        }
        assertTrue(verifySizeErr.message!!.contains("Tamanho de payload ou assinatura inválido"))
        val prevSizeErr = assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.readPreviousManifest(oversizedEnvelope, "com.barberflow.app", publicBase64)
        }
        assertTrue(prevSizeErr.message!!.contains("Payload do manifesto anterior inválido"))
        val chanSizeErr = assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.readIssuedAtFromManifest(oversizedEnvelope, "com.barberflow.app", publicBase64)
        }
        assertTrue(chanSizeErr.message!!.contains("Payload do manifesto do canal inválido"))

        for (badSigLength in listOf(7, 73)) {
            val badSigEnvelope = envelopeWith(baseBytes, ByteArray(badSigLength))
            val verifySigErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.verifyEnvelope(badSigEnvelope, "com.barberflow.app", publicBase64, 1500L)
            }
            assertTrue(verifySigErr.message!!.contains("Tamanho de payload ou assinatura inválido"))
            val prevSigErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.readPreviousManifest(badSigEnvelope, "com.barberflow.app", publicBase64)
            }
            assertTrue(prevSigErr.message!!.contains("Tamanho de assinatura inválido no manifesto anterior"))
            val chanSigErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.readIssuedAtFromManifest(badSigEnvelope, "com.barberflow.app", publicBase64)
            }
            assertTrue(chanSigErr.message!!.contains("Tamanho de assinatura inválido no manifesto do canal"))
        }

        // Fronteiras temporais: issuedAt == nowMs e aceito; issuedAt > expiresAt falha como janela invalida.
        val equalNowBytes = payloadJson(issuedAt = 1500L, expiresAt = 2000L).toByteArray(Charsets.UTF_8)
        assertEquals(
            1500L,
            UpdateManifestValidator.verifyEnvelope(envelopeWith(equalNowBytes, sign(equalNowBytes)), "com.barberflow.app", publicBase64, 1500L).issuedAt,
        )
        val invertedBytes = payloadJson(issuedAt = 2001L, expiresAt = 2000L).toByteArray(Charsets.UTF_8)
        val invertedErr = assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.verifyEnvelope(envelopeWith(invertedBytes, sign(invertedBytes)), "com.barberflow.app", publicBase64, 1500L)
        }
        assertTrue(invertedErr.message!!.contains("Janela de validade do manifesto inválida"))
    }

    @Test
    fun cli_atualizacaoManifesto_verifiesReferenceSignatureBeforeVersionIssuedAtAndApkHash() {
        val dir = File(tempFolder.root, "cofre-sig-antes")
        UpdateKeyVault(dir).create()
        val emptyApk = File(tempFolder.root, "android-app-release.apk").apply {
            writeBytes(ByteArray(0))
        }
        assertTrue(emptyApk.isFile)
        assertEquals(0L, emptyApk.length())
        val meta7 = writeAgpMetadata(
            File(tempFolder.root, "meta-sig-antes.json"),
            applicationId = "com.adegaflow.app",
            versionCode = 7,
            versionName = "0.6.0",
        )
        val futureIssuedAt = fixedNow.plusSeconds(86_400).toEpochMilli()
        val forgedPrevious = File(tempFolder.root, "anterior-v999-invalido.json").apply {
            val payloadB64 = Base64.getEncoder().encodeToString(
                """{"packageName":"com.adegaflow.app","versionCode":999,"issuedAt":$futureIssuedAt}"""
                    .toByteArray(Charsets.UTF_8),
            )
            val sigB64 = Base64.getEncoder().encodeToString(ByteArray(70) { 1 })
            writeText("""{"payload":"$payloadB64","signature":"$sigB64"}""", Charsets.UTF_8)
        }
        val outFile = File(tempFolder.root, "saida-sig-antes.json")

        val errPrev = ByteArrayOutputStream()
        val codePrev = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", emptyApk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--anterior", forgedPrevious.absolutePath,
                "--saida", outFile.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errPrev, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        val prevMsg = errPrev.toString(Charsets.UTF_8)
        assertEquals(1, codePrev)
        assertTrue("erro deve citar Assinatura ECDSA do manifesto anterior: $prevMsg", prevMsg.contains("Assinatura ECDSA do manifesto anterior"))
        assertFalse("não deve comparar versionCode antes da assinatura: $prevMsg", prevMsg.contains("999"))
        assertFalse("não deve comparar versionCode antes da assinatura: $prevMsg", prevMsg.contains("precisa ser maior"))
        assertFalse("não deve calcular hash do APK antes da assinatura: $prevMsg", prevMsg.contains("está vazio"))
        assertFalse(outFile.exists())

        val errCanal = ByteArrayOutputStream()
        val codeCanal = runCli(
            args = arrayOf(
                "atualizacao-manifesto",
                "--apk", emptyApk.absolutePath,
                "--metadata", meta7.absolutePath,
                "--url", releaseUrl,
                "--canal", forgedPrevious.absolutePath,
                "--saida", outFile.absolutePath,
                "--pasta", dir.absolutePath,
            ),
            out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
            err = PrintStream(errCanal, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        val canalMsg = errCanal.toString(Charsets.UTF_8)
        assertEquals(1, codeCanal)
        assertTrue("erro deve citar Assinatura ECDSA do manifesto do canal: $canalMsg", canalMsg.contains("Assinatura ECDSA do manifesto do canal"))
        assertFalse("não deve comparar issuedAt antes da assinatura: $canalMsg", canalMsg.contains("issuedAt"))
        assertFalse("não deve calcular hash do APK antes da assinatura: $canalMsg", canalMsg.contains("está vazio"))
        assertFalse(outFile.exists())
    }

    private fun writeRawManifest(
        file: File,
        payloadJson: String,
        signingKey: java.security.interfaces.ECPrivateKey? = null,
    ): File {
        val payloadBytes = payloadJson.toByteArray(Charsets.UTF_8)
        val payloadB64 = Base64.getEncoder().encodeToString(payloadBytes)
        val sigBytes = if (signingKey != null) {
            Signature.getInstance("SHA256withECDSA").run {
                initSign(signingKey)
                update(payloadBytes)
                sign()
            }
        } else {
            ByteArray(64) { 1 }
        }
        val sigB64 = Base64.getEncoder().encodeToString(sigBytes)
        file.writeText("""{"payload":"$payloadB64","signature":"$sigB64"}""", Charsets.UTF_8)
        return file
    }

    private fun assertPrivateMaterialAbsent(output: String, pkBytes: ByteArray, scalarHex: String) {
        assertFalse(output.contains(Base64.getEncoder().encodeToString(pkBytes)))
        assertFalse(output.contains(Base64.getUrlEncoder().withoutPadding().encodeToString(pkBytes)))
        assertFalse(output.contains(pkBytes.joinToString("") { "%02x".format(it) }, ignoreCase = true))
        assertFalse(output.contains(scalarHex, ignoreCase = true))
        assertFalse(output.contains(String(pkBytes, Charsets.ISO_8859_1)))
    }
}

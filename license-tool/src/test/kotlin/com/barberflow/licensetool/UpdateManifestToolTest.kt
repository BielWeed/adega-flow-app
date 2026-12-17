package com.barberflow.licensetool

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.PrintStream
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

        // > 180 dias ou <= 1 dia: recusado e não grava arquivo.
        for (badDays in listOf("181", "365", "1", "0", "-10", "abc")) {
            val badOut = File(tempFolder.root, "bad-$badDays.json")
            val err = ByteArrayOutputStream()
            val badCode = runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", metadata.absolutePath,
                    "--url", releaseUrl,
                    "--dias", badDays,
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
            clock = { fixedNow },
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
            clock = { fixedNow },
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
            clock = { fixedNow },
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

    private fun assertPrivateMaterialAbsent(output: String, pkBytes: ByteArray, scalarHex: String) {
        assertFalse(output.contains(Base64.getEncoder().encodeToString(pkBytes)))
        assertFalse(output.contains(Base64.getUrlEncoder().withoutPadding().encodeToString(pkBytes)))
        assertFalse(output.contains(pkBytes.joinToString("") { "%02x".format(it) }, ignoreCase = true))
        assertFalse(output.contains(scalarHex, ignoreCase = true))
        assertFalse(output.contains(String(pkBytes, Charsets.ISO_8859_1)))
    }
}

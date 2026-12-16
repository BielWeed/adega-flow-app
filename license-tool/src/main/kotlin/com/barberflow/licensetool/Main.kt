package com.barberflow.licensetool

import com.barberflow.licensing.DeviceCode
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.FileSystemException
import java.util.UUID
import kotlin.system.exitProcess

private const val INVALID_DEVICE_CODE_MESSAGE =
    "Código do aparelho inválido. Peça para o barbeiro copiar de novo em Instalação > Ativação."

private const val REGISTER_LOCKED_MESSAGE =
    "O arquivo registro.csv está aberto em outro programa (ex.: Excel). Feche-o e tente de novo."
private const val REGISTER_FAILED_MESSAGE =
    "Não foi possível gravar o registro.csv. Nenhum código foi gerado."

fun main(args: Array<String>) {
    val exitCode = runCli(args)
    if (exitCode != 0) {
        exitProcess(exitCode)
    }
}

internal fun defaultVaultDir(): File {
    val home = System.getenv("USERPROFILE")?.takeIf { it.isNotBlank() }
        ?: System.getProperty("user.home")
    return File(File(home, "Documents"), "BarberFlow-Licencas")
}

internal fun runCli(
    args: Array<String>,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
    defaultDirProvider: () -> File = ::defaultVaultDir,
): Int {
    var customDir: File? = null
    var cliente = ""
    val positional = mutableListOf<String>()

    var index = 0
    while (index < args.size) {
        val arg = args[index]
        when {
            arg == "--pasta" -> {
                if (index + 1 >= args.size || args[index + 1].isBlank()) {
                    err.println("Faltou informar a pasta depois de --pasta.")
                    return 1
                }
                customDir = File(args[index + 1])
                index += 2
            }
            arg.startsWith("--pasta=") -> {
                val path = arg.removePrefix("--pasta=")
                if (path.isBlank()) {
                    err.println("Faltou informar a pasta depois de --pasta=.")
                    return 1
                }
                customDir = File(path)
                index += 1
            }
            arg == "--cliente" -> {
                if (index + 1 >= args.size || args[index + 1].startsWith("--")) {
                    err.println("Faltou informar o nome do cliente depois de --cliente.")
                    return 1
                }
                cliente = args[index + 1]
                index += 2
            }
            arg.startsWith("--cliente=") -> {
                cliente = arg.removePrefix("--cliente=")
                index += 1
            }
            else -> {
                positional.add(arg)
                index += 1
            }
        }
    }

    if (positional.isEmpty()) {
        printUsage(err)
        return 1
    }

    val vaultDir = customDir ?: defaultDirProvider()
    val vault = KeyVault(vaultDir)

    return try {
        when (positional[0]) {
            "nova-chave" -> handleNewKey(positional, vaultDir, vault, out, err)
            "gerar" -> handleGenerate(positional, cliente, vault, out, err)
            else -> {
                err.println("Comando desconhecido: ${positional[0]}.")
                printUsage(err)
                1
            }
        }
    } catch (e: IllegalArgumentException) {
        err.println(e.message ?: "Dados inválidos.")
        1
    } catch (e: IllegalStateException) {
        err.println(e.message ?: "Não foi possível concluir a operação.")
        1
    } catch (_: Exception) {
        err.println("Ocorreu um erro inesperado ao executar a ferramenta.")
        1
    }
}

private fun handleNewKey(
    positional: List<String>,
    vaultDir: File,
    vault: KeyVault,
    out: PrintStream,
    err: PrintStream,
): Int {
    if (positional.size != 2) {
        err.println("Informe um nome para a chave. Exemplo: nova-chave bf-venda-2026-12")
        return 1
    }
    val kid = positional[1]
    val publicKeyBase64 = vault.create(kid)

    out.println("Chave de venda criada com sucesso!")
    out.println("Pasta das chaves: ${vaultDir.absolutePath}")
    out.println("Identificador (kid): $kid")
    out.println("Chave pública (SPKI base64): $publicKeyBase64")
    out.println()
    out.println("Conteúdo para android-app/licensing-keys.json:")
    out.println("""{"$kid":"$publicKeyBase64"}""")
    out.println()
    out.println("IMPORTANTE — FAÇA CÓPIA DE SEGURANÇA AGORA:")
    out.println("Copie a pasta inteira abaixo para um pen drive guardado fora deste computador:")
    out.println(vaultDir.absolutePath)
    out.println("Se perder essa pasta, você não conseguirá gerar novos códigos de ativação.")
    out.println("Nunca compartilhe o arquivo ${KeyVault.PRIVATE_KEY_FILE} com ninguém.")
    return 0
}

private fun handleGenerate(
    positional: List<String>,
    cliente: String,
    vault: KeyVault,
    out: PrintStream,
    err: PrintStream,
): Int {
    if (positional.size < 2) {
        err.println(INVALID_DEVICE_CODE_MESSAGE)
        return 2
    }
    val rawDeviceCode = positional.drop(1).joinToString(" ")
    val deviceId = DeviceCode.parse(rawDeviceCode)
    if (deviceId == null) {
        err.println(INVALID_DEVICE_CODE_MESSAGE)
        return 2
    }

    val (kid, privateKey) = vault.load()
    val licenseId = UUID.randomUUID()
    val token = ActivationIssuer(
        kid = kid,
        privateKey = privateKey,
        ids = { licenseId },
    ).issue(deviceId)

    // O registro é a memória do que foi vendido: sem gravá-lo, nenhum código sai (o token só existe
    // em memória até aqui). Excel aberto no registro.csv trava a gravação no Windows.
    try {
        vault.record(
            deviceCode = DeviceCode.format(deviceId),
            licenseId = licenseId.toString(),
            token = token,
            cliente = cliente,
        )
    } catch (_: FileSystemException) {
        err.println(REGISTER_LOCKED_MESSAGE)
        return 1
    } catch (_: IOException) {
        err.println(REGISTER_FAILED_MESSAGE)
        return 1
    }

    // Imprime apenas o código de ativação para o .bat copiar limpo para a área de transferência.
    out.println(token)
    return 0
}

private fun printUsage(err: PrintStream) {
    err.println("Uso:")
    err.println("  nova-chave <identificador> [--pasta <diretorio>]")
    err.println("  gerar <codigo-do-aparelho> [--cliente <nome>] [--pasta <diretorio>]")
}

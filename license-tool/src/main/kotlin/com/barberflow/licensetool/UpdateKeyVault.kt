package com.barberflow.licensetool

import java.io.File
import java.math.BigInteger
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Cofre local da chave de assinatura de manifestos de atualização dentro do app.
 *
 * Usa o mesmo diretório e abordagem do [KeyVault] de licenças, mas em arquivo separado
 * (`chave-atualizacao.pk8`). A chave privada nunca é impressa nem exposta em erros.
 */
class UpdateKeyVault(private val dir: File) {
    private val privateKeyFile = File(dir, PRIVATE_KEY_FILE)

    /**
     * Gera um par EC P-256, grava a chave privada em PKCS#8 (`chave-atualizacao.pk8`)
     * e devolve somente a chave pública em X.509 SPKI Base64 padrão.
     *
     * Lança [IllegalStateException] se `chave-atualizacao.pk8` já existir (nunca sobrescreve).
     */
    fun create(): String {
        if (privateKeyFile.exists()) {
            throw IllegalStateException(
                "Já existe uma chave de atualização nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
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
                "Já existe uma chave de atualização nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        } finally {
            privateBytes.fill(0.toByte())
        }

        return Base64.getEncoder().encodeToString(pair.public.encoded)
    }

    /** Carrega e valida a chave privada EC P-256 de `chave-atualizacao.pk8`. */
    fun loadPrivateKey(): ECPrivateKey {
        if (!privateKeyFile.isFile) {
            throw IllegalStateException(
                "A chave de atualização ($PRIVATE_KEY_FILE) não foi encontrada em ${dir.absolutePath}. " +
                    "Rode 'atualizacao-chaves' ou copie para essa pasta a cópia de segurança (pen drive) " +
                    "da pasta BarberFlow-Licencas.",
            )
        }

        val privateBytes = Files.readAllBytes(privateKeyFile.toPath())
        val privateKey = try {
            val generated = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateBytes))
            generated as? ECPrivateKey
                ?: throw IllegalStateException("O arquivo $PRIVATE_KEY_FILE não contém uma chave EC válida.")
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("Não foi possível ler a chave de atualização em ${dir.absolutePath}.")
        } finally {
            privateBytes.fill(0.toByte())
        }

        requireP256(privateKey.params)
        return privateKey
    }

    /** Deriva a chave pública EC P-256 (X.509 SPKI Base64) correspondente à chave privada. */
    fun derivePublicKeyBase64(privateKey: ECPrivateKey): String =
        Base64.getEncoder().encodeToString(deriveP256PublicKey(privateKey).encoded)

    companion object {
        const val PRIVATE_KEY_FILE = "chave-atualizacao.pk8"
    }
}

private val BIG_THREE: BigInteger = BigInteger.valueOf(3L)

internal fun deriveP256PublicKey(privateKey: ECPrivateKey): ECPublicKey {
    val params = privateKey.params
    requireP256(params)
    val field = params.curve.field as? ECFieldFp
        ?: throw IllegalArgumentException("A curva EC precisa usar campo primo (Fp).")
    val p = field.p
    val a = params.curve.a
    val order = params.order
    val scalar = privateKey.s
    require(scalar > BigInteger.ZERO && scalar < order) {
        "Escalar privado EC fora do intervalo válido."
    }

    var result = ECPoint.POINT_INFINITY
    var addend = params.generator
    var k = scalar
    while (k.signum() > 0) {
        if (k.testBit(0)) {
            result = ecAdd(result, addend, p, a)
        }
        addend = ecAdd(addend, addend, p, a)
        k = k.shiftRight(1)
    }

    check(result != ECPoint.POINT_INFINITY) { "Não foi possível derivar a chave pública EC P-256." }
    val namedP256 = AlgorithmParameters.getInstance("EC").apply {
        init(ECGenParameterSpec("secp256r1"))
    }.getParameterSpec(ECParameterSpec::class.java)
    return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(result, namedP256)) as ECPublicKey
}

private fun ecAdd(p1: ECPoint, p2: ECPoint, p: BigInteger, a: BigInteger): ECPoint {
    if (p1 == ECPoint.POINT_INFINITY) return p2
    if (p2 == ECPoint.POINT_INFINITY) return p1

    val x1 = p1.affineX
    val y1 = p1.affineY
    val x2 = p2.affineX
    val y2 = p2.affineY

    val lambda = if (x1 == x2) {
        if (y1.add(y2).mod(p).signum() == 0) {
            return ECPoint.POINT_INFINITY
        }
        val num = x1.multiply(x1).multiply(BIG_THREE).add(a).mod(p)
        val den = y1.shiftLeft(1).mod(p)
        num.multiply(den.modInverse(p)).mod(p)
    } else {
        val num = y2.subtract(y1).mod(p)
        val den = x2.subtract(x1).mod(p)
        num.multiply(den.modInverse(p)).mod(p)
    }

    val x3 = lambda.multiply(lambda).subtract(x1).subtract(x2).mod(p)
    val y3 = lambda.multiply(x1.subtract(x3)).subtract(y1).mod(p)
    return ECPoint(x3, y3)
}

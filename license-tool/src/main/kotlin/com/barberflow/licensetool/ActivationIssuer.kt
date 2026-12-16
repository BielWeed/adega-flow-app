package com.barberflow.licensetool

import java.security.AlgorithmParameters
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * Emite códigos de ativação vitalícios (tokens ES256 compactos) compatíveis com o LicenseVerifier
 * do aplicativo Android.
 */
class ActivationIssuer(
    private val kid: String,
    private val privateKey: ECPrivateKey,
    private val clock: () -> Instant = Instant::now,
    private val ids: () -> UUID = UUID::randomUUID,
) {
    init {
        require(kid.isNotBlank() && kid.length <= 128 && kid.none { it.code < 0x20 }) {
            "Identificador da chave (kid) inválido."
        }
        requireP256(privateKey.params)
    }

    /**
     * Gera o token compacto `header.claims.signature` (Base64URL sem padding e assinatura JOSE r||s
     * de 64 bytes) preso ao `deviceId` informado.
     */
    fun issue(deviceId: UUID): String {
        val licenseId = ids().toString().lowercase(Locale.ROOT)
        val deviceText = deviceId.toString().lowercase(Locale.ROOT)
        val issuedAt = clock().toString()

        val headerJson = """{"alg":"ES256","typ":"JWT","kid":"${jsonEscape(kid)}"}"""
        val claimsJson = buildString {
            append("{\"version\":1")
            append(",\"licenseId\":\"").append(licenseId).append('"')
            append(",\"businessId\":\"").append(deviceText).append('"')
            append(",\"deviceId\":\"").append(deviceText).append('"')
            append(",\"plan\":\"lifetime\"")
            append(",\"status\":\"active\"")
            append(",\"issuedAt\":\"").append(issuedAt).append('"')
            append(",\"expiresAt\":null}")
        }

        val encoder = Base64.getUrlEncoder().withoutPadding()
        val encodedHeader = encoder.encodeToString(headerJson.toByteArray(Charsets.UTF_8))
        val encodedClaims = encoder.encodeToString(claimsJson.toByteArray(Charsets.UTF_8))
        val signingInput = "$encodedHeader.$encodedClaims"

        val derSignature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(signingInput.toByteArray(Charsets.US_ASCII))
            sign()
        }
        val joseSignature = derToJose(derSignature)
        return "$signingInput.${encoder.encodeToString(joseSignature)}"
    }

    private fun jsonEscape(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                else -> append(ch)
            }
        }
    }
}

internal fun requireP256(params: ECParameterSpec) {
    val p256 = AlgorithmParameters.getInstance("EC").apply {
        init(ECGenParameterSpec("secp256r1"))
    }.getParameterSpec(ECParameterSpec::class.java)
    require(
        params.curve == p256.curve &&
            params.generator == p256.generator &&
            params.order == p256.order &&
            params.cofactor == p256.cofactor,
    ) { "A chave precisa usar a curva EC P-256 (secp256r1)." }
}

/** Converte uma assinatura ECDSA P-256 no formato ASN.1 DER para o formato JOSE r||s (64 bytes). */
internal fun derToJose(der: ByteArray): ByteArray {
    require(der.size >= 8 && der[0] == 0x30.toByte()) { "Assinatura ECDSA inválida." }
    var offset = 1
    val seqLenByte = der[offset++].toInt() and 0xFF
    val seqLen = if (seqLenByte and 0x80 == 0) {
        seqLenByte
    } else {
        val lenBytes = seqLenByte and 0x7F
        require(lenBytes in 1..2 && offset + lenBytes <= der.size) { "Tamanho de assinatura ECDSA inválido." }
        var len = 0
        repeat(lenBytes) { len = (len shl 8) or (der[offset++].toInt() and 0xFF) }
        len
    }
    require(offset + seqLen == der.size) { "Comprimento da assinatura ECDSA inconsistente." }

    val jose = ByteArray(64)
    offset = copyDerInteger(der, offset, jose, 0)
    offset = copyDerInteger(der, offset, jose, 32)
    require(offset == der.size) { "Assinatura ECDSA contém bytes excedentes." }
    return jose
}

private fun copyDerInteger(der: ByteArray, start: Int, dest: ByteArray, destOffset: Int): Int {
    require(start + 2 <= der.size && der[start] == 0x02.toByte()) { "Componente inteiro DER inválido." }
    val len = der[start + 1].toInt() and 0xFF
    val valueStart = start + 2
    val valueEnd = valueStart + len
    require(len > 0 && valueEnd <= der.size) { "Tamanho de componente inteiro DER inválido." }

    var trimStart = valueStart
    while (trimStart < valueEnd && der[trimStart] == 0.toByte()) {
        trimStart++
    }
    val significantLen = valueEnd - trimStart
    require(significantLen <= 32) { "Componente ECDSA excede 32 bytes." }
    System.arraycopy(der, trimStart, dest, destOffset + (32 - significantLen), significantLen)
    return valueEnd
}

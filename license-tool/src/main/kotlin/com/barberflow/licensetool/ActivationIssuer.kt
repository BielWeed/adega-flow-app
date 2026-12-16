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

        // ES256 (JOSE) é ECDSA P-256 + SHA-256 com a assinatura crua r||s de 64 bytes, que é
        // exatamente o formato P1363 do JDK: nada de converter DER à mão.
        val joseSignature = Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initSign(privateKey)
            update(signingInput.toByteArray(Charsets.US_ASCII))
            sign()
        }
        check(joseSignature.size == 64) { "Assinatura ES256 com tamanho inesperado." }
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

package com.barberflow.licensetool

import com.barberflow.licensing.DeviceCode
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivationIssuerTest {
    private val keyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private val privateKey = keyPair.private as ECPrivateKey
    private val publicKey = keyPair.public

    @Test
    fun issue_hasExactContract() {
        val kid = "bf-venda-test"
        val issuedAt = Instant.parse("2026-12-15T15:30:00Z")
        val licenseId = UUID.fromString("30000000-0000-4000-8000-000000000001")
        val deviceId = DeviceCode.deviceIdFor("aparelho-teste", "com.barberflow.app")

        val issuer = ActivationIssuer(
            kid = kid,
            privateKey = privateKey,
            clock = { issuedAt },
            ids = { licenseId },
        )
        val token = issuer.issue(deviceId)
        val parts = token.split('.')
        assertEquals(3, parts.size)

        val headerText = String(Base64.getUrlDecoder().decode(parts[0]), Charsets.UTF_8)
        assertEquals("""{"alg":"ES256","typ":"JWT","kid":"bf-venda-test"}""", headerText)
        val header = parseFlatJsonObject(headerText)
        assertEquals(listOf("alg", "typ", "kid"), header.keys.toList())
        assertEquals("ES256", header["alg"])
        assertEquals("JWT", header["typ"])
        assertEquals(kid, header["kid"])

        val claimsText = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
        val expectedClaimsText = """{"version":1,"licenseId":"$licenseId","businessId":"$deviceId","deviceId":"$deviceId","plan":"lifetime","status":"active","issuedAt":"2026-12-15T15:30:00Z","expiresAt":null}"""
        assertEquals(expectedClaimsText, claimsText)

        val claims = parseFlatJsonObject(claimsText)
        assertEquals(
            listOf("version", "licenseId", "businessId", "deviceId", "plan", "status", "issuedAt", "expiresAt"),
            claims.keys.toList(),
        )
        assertEquals(1, claims["version"])
        assertEquals(licenseId.toString(), claims["licenseId"])
        assertEquals(deviceId.toString(), claims["businessId"])
        assertEquals(deviceId.toString(), claims["deviceId"])
        assertEquals("lifetime", claims["plan"])
        assertEquals("active", claims["status"])
        assertEquals(issuedAt.toString(), claims["issuedAt"])
        assertTrue(claims.containsKey("expiresAt"))
        assertNull(claims["expiresAt"])

        val signatureBytes = Base64.getUrlDecoder().decode(parts[2])
        assertEquals(64, signatureBytes.size)

        val valid = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            verify(joseToDer(signatureBytes))
        }
        assertTrue("Assinatura ES256 deve validar após conversão r||s -> DER", valid)

        // Alterar o payload deve invalidar a assinatura.
        val tampered = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update("${parts[0]}.${parts[1]}A".toByteArray(Charsets.US_ASCII))
            verify(joseToDer(signatureBytes))
        }
        assertFalse(tampered)
    }

    @Test
    fun issue_isCanonicalBase64Url() {
        val issuer = ActivationIssuer(
            kid = "bf-venda-test",
            privateKey = privateKey,
            clock = { Instant.parse("2026-12-15T18:00:00Z") },
        )
        val deviceId = DeviceCode.deviceIdFor("dispositivo-base64", "com.barberflow.app")
        val urlSafePattern = Regex("^[A-Za-z0-9_-]+$")
        val canonicalEncoder = Base64.getUrlEncoder().withoutPadding()
        val decoder = Base64.getUrlDecoder()

        // Emite múltiplos tokens para exercitar variação aleatória de r e s na conversão DER -> JOSE.
        repeat(20) {
            val token = issuer.issue(deviceId)
            val parts = token.split('.')
            assertEquals(3, parts.size)
            for (segment in parts) {
                assertTrue("Segmento deve usar somente Base64URL sem padding: $segment", urlSafePattern.matches(segment))
                assertFalse("Segmento não pode conter '='", segment.contains('='))
                val decoded = decoder.decode(segment)
                assertEquals(segment, canonicalEncoder.encodeToString(decoded))
            }
            val sig = decoder.decode(parts[2])
            assertEquals(64, sig.size)
            val verified = Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey)
                update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
                verify(joseToDer(sig))
            }
            assertTrue(verified)
        }
    }

    /** Mesma conversão JOSE r||s -> ASN.1 DER usada pelo LicenseVerifier do aplicativo. */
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

    /** Mini-parser para objeto JSON plano (chaves string e valores string, inteiro ou null). */
    private fun parseFlatJsonObject(json: String): LinkedHashMap<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        var i = 0
        fun skipWs() {
            while (i < json.length && json[i].isWhitespace()) i++
        }
        fun readString(): String {
            assertEquals('"', json[i++])
            val sb = StringBuilder()
            while (i < json.length && json[i] != '"') {
                val ch = json[i++]
                if (ch == '\\') {
                    val escaped = json[i++]
                    when (escaped) {
                        '"', '\\', '/' -> sb.append(escaped)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> throw AssertionError("Escape JSON inesperado: \\$escaped")
                    }
                } else {
                    sb.append(ch)
                }
            }
            assertEquals('"', json[i++])
            return sb.toString()
        }

        skipWs()
        assertEquals('{', json[i++])
        skipWs()
        if (i < json.length && json[i] != '}') {
            while (true) {
                skipWs()
                val key = readString()
                assertFalse("Chave duplicada no JSON: $key", map.containsKey(key))
                skipWs()
                assertEquals(':', json[i++])
                skipWs()
                val value: Any? = when {
                    json[i] == '"' -> readString()
                    json.startsWith("null", i) -> {
                        i += 4
                        null
                    }
                    json[i] == '-' || json[i].isDigit() -> {
                        val start = i
                        if (json[i] == '-') i++
                        while (i < json.length && json[i].isDigit()) i++
                        json.substring(start, i).toInt()
                    }
                    else -> throw AssertionError("Valor JSON inesperado na posição $i: ${json.substring(i)}")
                }
                map[key] = value
                skipWs()
                when (json[i]) {
                    ',' -> i++
                    '}' -> break
                    else -> throw AssertionError("Esperado ',' ou '}' na posição $i")
                }
            }
        }
        assertEquals('}', json[i++])
        skipWs()
        assertEquals(json.length, i)
        return map
    }
}

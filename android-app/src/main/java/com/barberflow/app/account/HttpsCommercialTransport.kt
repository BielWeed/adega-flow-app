package com.barberflow.app.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.net.ssl.HttpsURLConnection
import java.net.URL

/** Fixed-origin requests from CommercialApi only. No redirect may receive credentials. */
class HttpsCommercialTransport: CommercialTransport {
    override suspend fun execute(request: ApiRequest): ApiReply = withContext(Dispatchers.IO) {
        val connection = URL(request.url).openConnection() as? HttpsURLConnection
            ?: throw CommercialException(ApiFailure.NOT_CONFIGURED)
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.requestMethod = "POST"
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.doOutput = true
            val bytes = request.body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status in 300..399) throw CommercialException(ApiFailure.INVALID_RESPONSE)
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use {
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 262_144) throw CommercialException(ApiFailure.INVALID_RESPONSE)
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }.orEmpty()
            ApiReply(status, body)
        } finally { connection.disconnect() }
    }
}

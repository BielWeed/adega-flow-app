package com.barberflow.app.update

import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** One explicit GET, bounded bytes/time, TLS platform trust, no redirects or credentials. */
class UpdateClient(private val configuration: UpdateConfiguration,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    fun check(packageName: String, currentVersion: Int, now: () -> Long = System::currentTimeMillis): VerifiedUpdate? {
        val started = System.nanoTime()
        val connection = open(URL(configuration.manifestUrl))
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.requestMethod = "GET"
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", UpdateDownloader.USER_AGENT)
            require(connection.responseCode == 200) { "Update endpoint unavailable" }
            require(connection.contentLengthLong <= UpdateVerifier.MAX_BYTES) { "Manifest too large" }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(2048)
                while (true) {
                    val count = input.read(buffer)
                    require(System.nanoTime() - started <= 30_000_000_000L) { "Update deadline exceeded" }
                    if (count == -1) break
                    require(output.size() + count <= UpdateVerifier.MAX_BYTES) { "Manifest too large" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return UpdateVerifier(configuration).verify(bytes.toString(Charsets.UTF_8), packageName, currentVersion, now())
        } finally { connection.disconnect() }
    }
}

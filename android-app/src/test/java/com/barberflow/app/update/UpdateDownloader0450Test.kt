package com.barberflow.app.update

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 0.4.50 (porta do Salão em Dia 0.5.10.1): o download pede o arquivo SEM compressão (`Accept-Encoding: identity`) e a
 * pasta de atualizações só vale se for MESMO uma pasta (arquivo comum no lugar dela falha com `STORAGE_ERROR`; a corrida
 * em que outra rota cria a pasta entre o teste e o `mkdirs()` não pode virar falha).
 */
class UpdateDownloader0450Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val payload = "adega-flow-apk-payload-0450".toByteArray(Charsets.UTF_8)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toLowerHex()

    private fun updateFor(url: String = "https://updates.example.test/v9.apk", versionCode: Int = 9) = VerifiedUpdate(
        versionCode = versionCode,
        versionName = "0.5.0",
        downloadUrl = url,
        sha256 = sha256(payload),
        expiresAt = Long.MAX_VALUE,
    )

    private fun okConnection(url: URL) = FakeConnection(
        url = url,
        code = 200,
        streamFactory = { ByteArrayInputStream(payload) },
        declaredLength = payload.size.toLong(),
    )

    @Test(timeout = 30_000)
    fun `every request asks for identity encoding so the declared length matches the bytes on the wire`() {
        val updatesDir = tempFolder.newFolder("updates-identity")
        val urls = listOf(
            "https://updates.example.test/v9.apk",
            "https://cdn.example.test/hop1",
            "https://cdn2.example.test/final.apk",
        )
        val connections = mutableListOf<FakeConnection>()
        val downloader = UpdateDownloader(
            updatesDir = updatesDir,
            open = { url ->
                val idx = urls.indexOf(url.toString())
                val conn = if (idx in 0 until urls.lastIndex) {
                    FakeConnection(url = url, code = 302, headers = mapOf("Location" to urls[idx + 1]))
                } else {
                    okConnection(url)
                }
                connections.add(conn)
                conn
            },
        )

        val file = downloader.download(updateFor(url = urls.first()))

        assertArrayEquals(payload, file.readBytes())
        assertEquals("o redirecionamento também é uma requisição", 3, connections.size)
        connections.forEach {
            assertEquals("identity", it.recordedRequestHeaders["Accept-Encoding"])
            assertEquals("application/octet-stream", it.recordedRequestHeaders["Accept"])
            assertEquals(UpdateDownloader.USER_AGENT, it.recordedRequestHeaders["User-Agent"])
        }
    }

    @Test(timeout = 30_000)
    fun `missing updates directory is created and the download proceeds`() {
        val updatesDir = File(tempFolder.root, "ainda-nao-existe")
        assertFalse(updatesDir.exists())
        val downloader = UpdateDownloader(updatesDir = updatesDir, open = { okConnection(it) })

        val file = downloader.download(updateFor())

        assertTrue(updatesDir.isDirectory)
        assertEquals(File(updatesDir, "9.apk"), file)
        assertArrayEquals(payload, file.readBytes())
    }

    @Test(timeout = 30_000)
    fun `regular file where the updates directory should be fails with STORAGE_ERROR before any request`() {
        val notADirectory = tempFolder.newFile("updates-is-a-file")
        var opened = 0
        val downloader = UpdateDownloader(
            updatesDir = notADirectory,
            open = {
                opened += 1
                okConnection(it)
            },
        )

        try {
            downloader.download(updateFor())
            fail("Esperava STORAGE_ERROR com arquivo comum no lugar da pasta")
        } catch (error: UpdateDownloadException) {
            assertEquals(UpdateDownloadFailure.STORAGE_ERROR, error.failure)
            assertEquals(UpdateFailureReason.STORAGE_FULL, classifyDownloadFailure(error))
        }
        assertEquals("nenhuma conexão pode abrir se não há pasta para gravar", 0, opened)
        assertTrue("o arquivo comum não pode ser apagado nem trocado", notADirectory.isFile)
    }

    @Test(timeout = 30_000)
    fun `concurrent creation of the updates directory makes mkdirs false but the download still succeeds`() {
        val path = File(tempFolder.root, "criada-por-outra-rota")
        // A outra rota (vigia, outro painel) cria a pasta entre o isDirectory e o mkdirs: mkdirs() devolve false, e a pasta existe.
        val racing = object : File(path.path) {
            override fun mkdirs(): Boolean {
                path.mkdirs()
                return false
            }
        }
        val downloader = UpdateDownloader(updatesDir = racing, open = { okConnection(it) })

        val file = downloader.download(updateFor())

        assertTrue(path.isDirectory)
        assertArrayEquals(payload, file.readBytes())
    }

    @Test(timeout = 30_000)
    fun `mkdirs false and no directory afterwards is still STORAGE_ERROR`() {
        val path = File(tempFolder.root, "nunca-criada")
        val failing = object : File(path.path) {
            override fun mkdirs(): Boolean = false
        }
        val downloader = UpdateDownloader(updatesDir = failing, open = { okConnection(it) })

        try {
            downloader.download(updateFor())
            fail("Esperava STORAGE_ERROR quando a pasta não existe depois do mkdirs")
        } catch (error: UpdateDownloadException) {
            assertEquals(UpdateDownloadFailure.STORAGE_ERROR, error.failure)
        }
        assertFalse(path.exists())
    }

    private class FakeConnection(
        url: URL,
        private val code: Int,
        private val streamFactory: () -> InputStream = { ByteArrayInputStream(ByteArray(0)) },
        private val declaredLength: Long = -1L,
        private val headers: Map<String, String> = emptyMap(),
    ) : HttpsURLConnection(url) {
        val recordedRequestHeaders = LinkedHashMap<String, String>()

        override fun setRequestProperty(key: String, value: String) {
            recordedRequestHeaders[key] = value
            super.setRequestProperty(key, value)
        }

        override fun getResponseCode(): Int = code
        override fun getContentLengthLong(): Long = declaredLength
        override fun getHeaderField(name: String?): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        override fun getInputStream(): InputStream = streamFactory()
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
        override fun getCipherSuite(): String = "TEST_ONLY"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}

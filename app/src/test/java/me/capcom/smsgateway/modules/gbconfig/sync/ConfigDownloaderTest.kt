package me.capcom.smsgateway.modules.gbconfig.sync

import me.capcom.smsgateway.modules.gbconfig.GbConfigException
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ConfigDownloaderTest {
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val trusting = HandshakeCertificates.Builder()
        .addTrustedCertificate(certificate.certificate)
        .build()
    private val server = MockWebServer()
    private val plainServer = MockWebServer()

    private val downloader = ConfigDownloader(
        ConfigDownloader.defaultClient().newBuilder()
            .sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager)
            .readTimeout(500, TimeUnit.MILLISECONDS)
            .build()
    )

    private val url get() = server.url("/bots.gbconfig.enc?token=s3cret").toString()

    @Before
    fun setUp() {
        server.useHttps(
            HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory()
        )
        server.start()
        plainServer.start()
    }

    @After
    fun tearDown() {
        server.close()
        plainServer.close()
    }

    private fun answer(code: Int = 200, body: String = "", change: MockResponse.Builder.() -> Unit = {}) =
        server.enqueue(MockResponse.Builder().code(code).body(body).apply(change).build())

    private fun error(url: String = this.url, downloader: ConfigDownloader = this.downloader): String {
        val message = assertThrows(GbConfigException::class.java) { downloader.download(url) }.message!!
        assertFalse(message, message.contains("s3cret") || message.contains("localhost"))
        return message
    }

    @Test
    fun `only HTTPS addresses are accepted`() {
        assertEquals("https://example.com/a", ConfigDownloader.requireValid(" https://example.com/a\n"))
        assertEquals("HTTPS://example.com", ConfigDownloader.requireValid("HTTPS://example.com"))

        listOf(
            "http://example.com/bots.gbconfig.enc",
            "http://127.0.0.1/bots.gbconfig.enc",
            "ftp://example.com/a", "file:///sdcard/a", "content://a/b",
            "example.com/a", "https://", "https:// a", "",
        ).forEach {
            assertThrows(it, GbConfigException::class.java) { ConfigDownloader.requireValid(it) }
            error(it)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an address with a password is rejected instead of losing it`() {
        listOf("https://user:pass@example.com/a", "https://user@example.com/a").forEach {
            assertThrows(it, GbConfigException::class.java) { ConfigDownloader.requireValid(it) }
        }
    }

    @Test
    fun `gets the exact bytes`() {
        answer(body = "{\"version\": 1}\n")
        val config = downloader.download(url)

        assertEquals("{\"version\": 1}\n", String(config.copyContent()))
        assertEquals(ConfigSource.Url, config.source)
        assertEquals(SyncedConfig.sha256("{\"version\": 1}\n".toByteArray()), config.sha256)
        val request = server.takeRequest()
        assertEquals("/bots.gbconfig.enc?token=s3cret", request.target)
        assertNull(request.headers["Authorization"])
    }

    @Test
    fun `exactly 256 KB are fine, one byte more isn't`() {
        assertEquals(256 * 1024, GbConfigReader.MAX_BYTES)
        val largest = "x".repeat(GbConfigReader.MAX_BYTES)

        answer(body = largest)
        assertArrayEquals(largest.toByteArray(), downloader.download(url).copyContent())

        answer(body = largest + "x")
        assertEquals("The file is larger than 256 KB", error())
    }

    @Test
    fun `the limit also holds when the server doesn't tell the size`() {
        answer { chunkedBody("x".repeat(GbConfigReader.MAX_BYTES * 4), 8192) }
        assertEquals("The file is larger than 256 KB", error())
    }

    @Test
    fun `the limit counts the unpacked bytes`() {
        val packed = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(ByteArray(GbConfigReader.MAX_BYTES * 20)) }
        }.toByteArray()
        assertTrue(packed.size < GbConfigReader.MAX_BYTES)
        answer {
            body(okio.Buffer().write(packed))
            setHeader("Content-Encoding", "gzip")
        }
        assertEquals("The file is larger than 256 KB", error())
    }

    @Test
    fun `server errors are named`() {
        answer(404, "s3cret")
        assertEquals("The server answered HTTP 404", error())
        answer(500)
        assertEquals("The server answered HTTP 500", error())
    }

    @Test
    fun `redirects are followed, but never to plain HTTP`() {
        answer(302) { setHeader("Location", "/moved") }
        answer(body = "moved")
        assertEquals("moved", String(downloader.download(url).copyContent()))

        answer(302) { setHeader("Location", plainServer.url("/s3cret").toString()) }
        assertEquals("The server forwards to an address without HTTPS", error())
        assertEquals(0, plainServer.requestCount)
    }

    @Test
    fun `connection problems are explained`() {
        assertEquals("The HTTPS connection failed. Check the address and the certificate of the server", error(downloader = ConfigDownloader()))

        answer { headersDelay(3, TimeUnit.SECONDS) }
        assertEquals("The server took too long to answer", error())

        val closed = url
        server.close()
        assertEquals("The server can't be reached", error(closed))

        val offline = ConfigDownloader(OkHttpClient.Builder().dns { throw java.net.UnknownHostException(it) }.build())
        assertEquals(
            "The server can't be found. Check the address and your connection",
            error("https://example.com/s3cret", offline)
        )
    }
}

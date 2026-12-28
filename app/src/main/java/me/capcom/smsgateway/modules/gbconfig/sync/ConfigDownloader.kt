package me.capcom.smsgateway.modules.gbconfig.sync

import me.capcom.smsgateway.modules.gbconfig.GbConfigException
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSender
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Gets a config from the user's own HTTPS address. */
class ConfigDownloader(private val client: OkHttpClient = defaultClient()) {
    /** @throws GbConfigException with a message for the user, which never contains the address */
    fun download(url: String): SyncedConfig {
        val request = Request.Builder()
            .url(parse(url))
            .header("User-Agent", WebhookSender.USER_AGENT)
            .header("Cache-Control", "no-cache")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.isRedirect && response.header("Location") != null) fail("The server forwards to an address without HTTPS")
                if (!response.isSuccessful) fail("The server answered HTTP ${response.code}")
                if (response.body.contentLength() > GbConfigReader.MAX_BYTES) fail(TOO_LARGE)

                // The length can be missing or wrong.
                val content = response.body.byteStream().use(GbConfigReader::readLimited)
                if (content.size > GbConfigReader.MAX_BYTES) fail(TOO_LARGE)
                return SyncedConfig(ConfigSource.Url, content)
            }
        } catch (e: IOException) {
            // With several IP addresses, the first one can fail in a less telling way than the next.
            val attempts = listOf<Throwable>(e) + e.suppressed
            fail(
                when {
                    attempts.any { it is SSLException } -> "The HTTPS connection failed. Check the address and the certificate of the server"
                    e is UnknownHostException -> "The server can't be found. Check the address and your connection"
                    e is InterruptedIOException -> "The server took too long to answer"
                    else -> "The server can't be reached"
                }
            )
        }
    }

    companion object {
        private val TOO_LARGE = "The file is larger than ${GbConfigReader.MAX_BYTES / 1024 / 1024} MB"

        /** @throws GbConfigException with a message for the user */
        fun requireValid(raw: String): String = raw.trim().also(::parse)

        private fun parse(url: String): HttpUrl {
            val parsed = url.toHttpUrlOrNull()
            if (parsed == null || !parsed.isHttps) fail("The address must start with https://")
            // OkHttp would leave them out without a word.
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                fail("The address can't contain a user name or password")
            }
            return parsed
        }

        private fun fail(message: String): Nothing = throw GbConfigException(message)

        /** Redirects are fine because no key is sent, but only from HTTPS to HTTPS. */
        internal fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }
}

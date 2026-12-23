package me.capcom.smsgateway.modules.localserver

import com.google.gson.JsonParser
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.testing.GatewayRule
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController
import java.net.ServerSocket

@RunWith(RobolectricTestRunner::class)
class WebServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val client = OkHttpClient()
    private val port = ServerSocket(0).use { it.localPort }
    private lateinit var service: ServiceController<WebService>

    @Before
    fun startServer() {
        PreferencesStorage(gateway.get(), "localserver").set("PORT", port)
        service = Robolectric.buildService(WebService::class.java).create()
    }

    @After
    fun stopServer() {
        service.destroy()
    }

    @Test
    fun `the server starts and answers`() {
        client.newCall(request("/").build()).execute().use {
            assertEquals(200, it.code)
        }
    }

    @Test
    fun `requests without a login are refused`() {
        client.newCall(request("/webhooks", login = false).build()).execute().use {
            assertEquals(401, it.code)
        }
    }

    @Test
    fun `a webhook secret can be set but is never returned`() {
        val body = """
            {"id": "hook", "url": "https://example.com/hook", "event": "sms:received",
             "authMode": "BEARER", "secret": "whk_from_api"}
        """.trimIndent()

        val created = client.newCall(
            request("/webhooks").post(body.toRequestBody("application/json".toMediaType())).build()
        ).execute().use {
            assertEquals(201, it.code)
            it.body.string()
        }
        val listed = client.newCall(request("/webhooks").build()).execute().use { it.body.string() }

        listOf(created, listed).forEach { assertFalse(it, "whk_from_api" in it) }
        val webhook = JsonParser.parseString(listed).asJsonArray.single().asJsonObject
        assertEquals("BEARER", webhook["authMode"].asString)
        assertNull(webhook["secret"])
        assertEquals("whk_from_api", gateway.get<SecretStore>().get(SecretStore.webhook("hook")))
        assertEquals(true, gateway.get<WebHooksService>().hasOwnSecret("hook"))
    }

    private fun request(path: String, login: Boolean = true): Request.Builder {
        val settings = gateway.get<LocalServerSettings>()
        return Request.Builder().url("http://127.0.0.1:$port$path").apply {
            if (login) header("Authorization", Credentials.basic(settings.username, settings.password))
        }
    }
}

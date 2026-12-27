package me.capcom.smsgateway.modules.localserver

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.data.AppDatabase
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

    private fun postToken(scopes: List<String>, token: String? = null): Pair<Int, JsonObject> {
        val body = """{"scopes": [${scopes.joinToString { "\"$it\"" }}], "ttl": 60}"""
        val request = request("/auth/token", login = token == null)
            .post(body.toRequestBody("application/json".toMediaType()))
        token?.let { request.header("Authorization", "Bearer $it") }
        return client.newCall(request.build()).execute().use {
            it.code to JsonParser.parseString(it.body.string()).asJsonObject
        }
    }

    private fun newToken(vararg scopes: String): JsonObject {
        val (code, token) = postToken(scopes.toList())
        assertEquals(201, code)
        return token
    }

    private fun statusOf(path: String, token: String): Int = client.newCall(
        request(path, login = false).header("Authorization", "Bearer $token").build()
    ).execute().use { it.code }

    @Test
    fun `a token can only create tokens with its own scopes`() {
        val manager = newToken("tokens:manage", "webhooks:list")["access_token"].asString

        assertEquals(201, postToken(listOf("webhooks:list"), manager).first)
        assertEquals(403, postToken(listOf("all:any"), manager).first)
        assertEquals(403, postToken(listOf("webhooks:list", " messages:send "), manager).first)

        val admin = newToken("all:any")["access_token"].asString
        assertEquals(201, postToken(listOf("messages:send"), admin).first)
    }

    @Test
    fun `a token that is revoked or not known any more is refused`() {
        val known = newToken("webhooks:list")
        val token = known["access_token"].asString
        assertEquals(200, statusOf("/webhooks", token))

        gateway.get<AppDatabase>().openHelper.writableDatabase
            .execSQL("DELETE FROM tokens WHERE id = '${known["id"].asString}'")
        assertEquals(401, statusOf("/webhooks", token))

        val revoked = newToken("webhooks:list")
        runBlocking { gateway.get<AppDatabase>().tokensDao().revokeWithChildren(revoked["id"].asString) }
        assertEquals(401, statusOf("/webhooks", revoked["access_token"].asString))
    }

    @Test
    fun `a wrong name or password is refused`() {
        val settings = gateway.get<LocalServerSettings>()
        listOf(
            settings.username to "wrong",
            "wrong" to settings.password,
            settings.username to settings.password + "x",
        ).forEach { (name, password) ->
            val request = request("/webhooks", login = false)
                .header("Authorization", Credentials.basic(name, password)).build()
            assertEquals(401, client.newCall(request).execute().use { it.code })
        }
    }

    private fun request(path: String, login: Boolean = true): Request.Builder {
        val settings = gateway.get<LocalServerSettings>()
        return Request.Builder().url("http://127.0.0.1:$port$path").apply {
            if (login) header("Authorization", Credentials.basic(settings.username, settings.password))
        }
    }
}

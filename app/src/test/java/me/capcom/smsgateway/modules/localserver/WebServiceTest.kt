package me.capcom.smsgateway.modules.localserver

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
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
import java.util.Date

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

    private fun inbox(query: String): List<JsonObject> =
        client.newCall(request("/inbox?$query").build()).execute().use {
            assertEquals(200, it.code)
            val items = JsonParser.parseString(it.body.string()).asJsonArray.map { item -> item.asJsonObject }
            assertEquals(items.size.toString(), it.header("X-Total-Count"))
            items
        }

    @Test
    fun `the inbox is filtered by conversation and sender`() {
        val inbox = gateway.get<IncomingMessagesService>()
        fun rcs(text: String, sender: String, key: String) = inbox.save(
            InboxMessage.Notification(
                text, null, false, null, false, sender, Date(1_000),
                conversationTitle = "Family", conversationKey = key,
            )
        )
        rcs("one", "+15555550100", "conv-1")
        rcs("two", "Ada", "conv-1")
        rcs("three", "+15555550100", "conv-2")
        inbox.save(InboxMessage.Text("four", "(555) 555-0100", Date(2_000), null))
        inbox.save(InboxMessage.Text("five", "55501", Date(3_000), null))

        fun texts(query: String) = inbox(query).map { it["contentPreview"].asString }.toSet()
        assertEquals(5, inbox("").size)
        assertEquals(setOf("one", "two"), texts("conversationKey=conv-1"))
        assertEquals(setOf("one"), texts("conversationKey=conv-1&sender=555-555-0100"))
        assertEquals(setOf("one", "three", "four"), texts("sender=%2B15555550100"))
        assertEquals(setOf("two"), texts("sender=ada"))
        assertEquals(setOf("five"), texts("sender=55501"))
        assertEquals("a short code is no ending of a number", emptySet<String>(), texts("sender=50100"))
        assertEquals(emptySet<String>(), texts("sender=%25"))

        val message = inbox("conversationKey=conv-2").single()
        assertEquals("conv-2", message["conversationKey"].asString)
        assertEquals("Family", message["conversationTitle"].asString)
        assertNull(inbox("sender=55501").single()["conversationKey"])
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

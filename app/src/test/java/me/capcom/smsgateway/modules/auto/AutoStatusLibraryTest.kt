package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Color
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.gateway.CloudMonitor
import me.capcom.smsgateway.modules.gateway.GatewayApi
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.rcs.RcsMonitor
import me.capcom.smsgateway.modules.rcs.RcsSettings
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class AutoStatusLibraryTest {
    @get:Rule
    val gateway = GatewayRule()

    private val library get() = gateway.get<AutoStatusLibrary>()
    private val cloud get() = gateway.get<CloudMonitor>()

    private fun entries(tab: AutoTab, now: Long = System.currentTimeMillis()) =
        runBlocking { library.entries(tab, now) }

    private fun status(id: String) = entries(AutoTab.Status).first { it.id == "status/$id" }

    /** AndroidX remembers the last value for the whole process, so later tests need it reset. */
    @Before
    @After
    fun revokeNotificationAccess() = setListeners("")

    private fun setListeners(value: String) {
        Settings.Secure.putString(gateway.context.contentResolver, "enabled_notification_listeners", value)
        MessagesNotificationListener.hasAccess(gateway.context)
    }

    private fun startGateway() =
        ReflectionHelpers.setField(gateway.get<OrchestratorService>(), "isRunning", true)

    private fun receive(text: String, sender: String = "+15555550100", time: Long = System.currentTimeMillis()) =
        runBlocking {
            gateway.get<ReceiverService>().process(
                gateway.context, InboxMessage.Text(text, sender, Date(time), null), MessageChannel.SmsBroadcast
            )
        }

    private fun answer(status: (path: String) -> Int = { 200 }) {
        gateway.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse(code = status(request.url.encodedPath))
        }
    }

    private fun deliver() = runBlocking { gateway.get<WebhookDeliveryService>().processDue() }

    @Test
    fun `the cloud server shows each state`() {
        val settings = gateway.get<GatewaySettings>()
        fun shown() = status("cloud").subtitle

        settings.enabled = false
        assertEquals("Off", shown())
        settings.enabled = true
        assertEquals("On, but the gateway is stopped", shown())
        startGateway()
        assertEquals("On, but not signed in", shown())
        settings.registrationInfo = GatewayApi.DeviceRegisterResponse("device", "token", "login", "password")
        assertEquals("On, not connected yet", shown())

        cloud.onConnected()
        assertEquals("Connected", shown())
        cloud.onDisconnected()
        assertEquals("Connection lost, trying again", shown())
        cloud.onRefused()
        cloud.onDisconnected()
        assertEquals("The server refused the login", shown())
        cloud.onConnected()
        assertEquals("Connected", shown())
        cloud.onStopped()
        assertEquals("On, not connected yet", shown())

        settings.fcmToken = "push"
        assertEquals("Active", shown())
        settings.fcmToken = null
        settings.registrationInfo = null
    }

    @Test
    fun `the rcs listener shows what is missing`() {
        fun shown() = status("rcs").subtitle
        assertEquals("Off", shown())

        gateway.get<RcsSettings>().enabled = true
        assertEquals("Notification access is missing. When parked: App info > Allow restricted settings", shown())
        setListeners(MessagesNotificationListener.component(gateway.context).flattenToString())
        assertEquals("On, but the gateway is stopped", shown())
        startGateway()
        assertEquals("Android has not connected it", shown())
        gateway.get<RcsMonitor>().isBound = true
        assertEquals("Active", shown())
    }

    @Test
    fun `the queue and the last message are counted`() {
        assertEquals("0 pending, 0 failed", status("queue").subtitle)
        assertEquals("The delivery queue is empty, and nothing failed.", status("queue").speech)
        assertEquals("None yet", status("last").subtitle)

        answer { if (it == "/wrong") 400 else 503 }
        gateway.addTarget("/down") { copy(senders = listOf("*")) }
        gateway.addTarget("/wrong") { copy(senders = listOf("*")) }
        receive("one", time = System.currentTimeMillis() - 5 * 60_000)
        deliver()
        receive("two", time = System.currentTimeMillis() - 2 * 60_000)

        assertEquals("2 pending, 2 failed", status("queue").subtitle)
        assertEquals("The delivery queue has 2 pending and 2 failed.", status("queue").speech)
        assertEquals("2 minutes ago", status("last").subtitle)
        assertEquals("The last message was forwarded 2 minutes ago.", status("last").speech)
    }

    @Test
    fun `a bot shows its deliveries and when it was active`() {
        assertEquals(listOf("No bots yet"), entries(AutoTab.Bots).map { it.title })

        answer()
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas", senders = listOf("*")) }
        gateway.addTarget("/juno") { copy(name = "Juno", enabled = false) }
        gateway.addTarget("/x") { copy(name = "https://example.com/hook", prefixes = listOf("x:")) }
        receive("one")
        receive("two")
        deliver()
        runBlocking { gateway.get<WebhookTargetsService>().sendTestPing(atlas) }

        val bots = entries(AutoTab.Bots, gateway.now + 3 * 60 * 60_000)
        assertEquals(
            listOf(
                "Atlas" to "On · 2 deliveries in 24 hours · active 3 hours ago",
                "Juno" to "Off · not active lately",
                "Bot 3" to "On · not active lately",
            ),
            bots.map { it.title to it.subtitle }
        )
        assertEquals(
            listOf(
                "Atlas is on, with 2 deliveries in 24 hours, and was last active 3 hours ago.",
                "Juno is off and was not active lately.",
                "Bot 3 is on, but was not active lately.",
            ),
            bots.map { it.speech }
        )
        assertEquals(
            "On · 0 deliveries in 24 hours · active 2 days ago",
            entries(AutoTab.Bots, gateway.now + 49 * 60 * 60_000L).first().subtitle
        )
    }

    @Test
    fun `recent has the last ten routed or dropped messages`() {
        assertEquals(listOf("No messages yet"), entries(AutoTab.Recent).map { it.title })

        gateway.addTarget("/atlas") { copy(name = "Atlas") }
        gateway.get<FilterSettings>().rules = FilterRules(blockedKeywords = listOf("sale"))
        val now = System.currentTimeMillis()
        repeat(12) { receive("hello $it", sender = "Bank $it", time = now - (12 - it) * 60_000L) }
        receive("big sale", sender = "Shop", time = now)
        // Same second, another text: the ids still differ.
        receive("small sale", sender = "Shop", time = now)

        val recent = entries(AutoTab.Recent, now)
        assertEquals(10, recent.size)
        assertEquals(10, recent.map { it.id }.toSet().size)
        assertEquals("Not forwarded: it contains a blocked keyword · just now", recent[0].subtitle)
        assertEquals(
            "A message from Shop, received just now, was not forwarded because it contains a blocked keyword.",
            recent[0].speech
        )
        assertEquals("Bank 11" to "To Atlas · 1 minute ago", recent[2].title to recent[2].subtitle)
        assertEquals("A message from Bank 11 went to Atlas 1 minute ago.", recent[2].speech)
    }

    @Test
    fun `the second copy of a message doesn't show twice`() {
        gateway.addTarget()
        val now = Date()
        runBlocking {
            val receiver = gateway.get<ReceiverService>()
            receiver.process(
                gateway.context, InboxMessage.Text("hello", "+15555550100", now, null), MessageChannel.SmsBroadcast
            )
            receiver.process(
                gateway.context,
                InboxMessage.Notification("hello", null, false, null, false, "+15555550100", now),
                MessageChannel.Notification
            )
        }
        assertEquals(listOf("Unknown sender"), entries(AutoTab.Recent).map { it.title })
    }

    @Test
    fun `a number shows the name from the contacts, unless that has a number too`() {
        shadowOf(gateway.context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
        Robolectric.buildContentProvider(Contacts::class.java).create(ContactsContract.AUTHORITY)
        gateway.addTarget()
        receive("one", sender = "+15555550100")
        receive("two", sender = "+15555550101")

        assertEquals(setOf("Ada Example", "Unknown sender"), entries(AutoTab.Recent).map { it.title }.toSet())
    }

    @Test
    fun `bots and their messages have a portrait, and nothing else does`() {
        val avatars = gateway.get<BotAvatars>()
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas", prefixes = listOf("atlas:")) }
        val number = gateway.addTarget("/x") { copy(name = "+1 555 555 0177", prefixes = listOf("x:")) }
        avatars.set(atlas.id, Pictures.avatar(Color.RED))
        gateway.get<FilterSettings>().rules = FilterRules(blockedKeywords = listOf("sale"))
        val now = System.currentTimeMillis()
        receive("atlas: hi", time = now - 1_000)
        receive("x: hi", time = now - 2_000)
        receive("atlas: sale", time = now - 3_000)

        val picture = avatars.getAll().getValue(atlas.id)
        // The number is not even shown as an initial.
        val initials = avatars.initials("Bot 2", number.id)
        assertEquals(listOf(picture, initials), entries(AutoTab.Bots).map { it.portrait })
        assertEquals(listOf(picture, initials, null), entries(AutoTab.Recent).map { it.portrait })
        assertTrue(entries(AutoTab.Status).all { it.portrait == null })
        assertSame(picture, runBlocking { library.entry("bots/${atlas.id}") }!!.portrait)
    }

    @Test
    fun `a message to a bot that is gone or not clear never gets the picture of another one`() {
        val avatars = gateway.get<BotAvatars>()
        val old = gateway.addTarget("/old") { copy(name = "Atlas") }
        receive("hi")
        gateway.get<WebhookTargetsService>().delete(old.id)
        val initials = avatars.initials("Atlas", "Atlas")
        assertSame(initials, entries(AutoTab.Recent).single().portrait)

        repeat(2) { avatars.set(gateway.addTarget("/$it") { copy(name = "Atlas") }.id, Pictures.avatar(Color.RED)) }
        assertSame(initials, entries(AutoTab.Recent).single().portrait)
        assertEquals(1, entries(AutoTab.Recent).size)
    }

    @Test
    fun `a new picture refreshes the car`() = runBlocking {
        val atlas = gateway.addTarget("/atlas")
        val change = async(Dispatchers.Default) { withTimeout(5_000) { library.changes.first() } }
        while (!change.isCompleted) {
            gateway.get<BotAvatars>().set(atlas.id, Pictures.avatar(Color.RED))
            delay(20)
        }
        change.await()
    }

    @Test
    fun `an entry is found by its id until it is gone`() {
        val bot = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        assertEquals("Atlas", runBlocking { library.entry("bots/${bot.id}") }!!.title)
        gateway.get<WebhookTargetsService>().delete(bot.id)
        listOf("bots/${bot.id}", "bots", "", "other/1", "status/other").forEach {
            assertNull(it, runBlocking { library.entry(it) })
        }
        assertNotNull(runBlocking { library.entry("status/cloud") })
    }

    /** Every private value goes through the real pipeline, in every place that could show it. */
    @Test
    fun `nothing private is ever shown or spoken`() {
        startGateway()
        gateway.get<GatewaySettings>().registrationInfo =
            GatewayApi.DeviceRegisterResponse("device-id-77", "token-88", "LOGIN99", "password-66")
        gateway.get<CloudMonitor>().onConnected()
        gateway.get<FilterSettings>().rules =
            FilterRules(blockedKeywords = listOf("confidential"), dropOneTimeCodes = true)
        answer { if (it == "/fail") 503 else 200 }

        gateway.addTarget("/hook-path", "whk_topsecret") { copy(name = "Atlas", senders = listOf("*")) }
        gateway.addTarget("/fail", "whk_other") { copy(name = "+1 555 555 0177", senders = listOf("*")) }
        gateway.addTarget("/named") { copy(name = "Hook example.com/abc whk_inname", senders = listOf("*")) }

        // Recent line ids are the message time. A wall clock that happens to
        // contain "771" used to fail this test. These times never do.
        val shownAt = 1_700_000_000_000L
        receive("Dinner at eight, gate word is swordfish", "+15555550123", shownAt)
        receive("Your login code is 482913", "Bank", shownAt + 1)
        receive("Your code is 771 204", "+15555550124", shownAt + 2)
        receive("A confidential offer", "+1 (555) 555-0125", shownAt + 3)
        receive("Hi there", "Mallory +15555550126", shownAt + 4)
        receive("Hi again", "https://example.com/phish", shownAt + 5)
        receive("Use 604118 now", "604118 is your code", shownAt + 6)
        receive("Short code text", "55501", shownAt + 7)
        deliver()

        val entries = AutoTab.entries.flatMap { entries(it, shownAt + 30_000) }
        assertEquals(4 + 3 + 8, entries.size)
        entries.forEach { entry ->
            val item = "${entry.id}\n${entry.title}\n${entry.subtitle}\n${entry.speech}"
            FORBIDDEN.forEach { assertFalse("$it in $item", item.contains(it, ignoreCase = true)) }
            val visible = "${entry.title}\n${entry.subtitle}\n${entry.speech}"
            assertFalse(visible, Regex("\\d(\\D?\\d){3}").containsMatchIn(visible))
            assertTrue("one sentence: ${entry.speech}", Regex("[^.!?]+\\.").matches(entry.speech))
        }
        assertEquals(
            listOf("Atlas", "Bot 2", "Bot 3"), entries(AutoTab.Bots).map { it.title }
        )
        assertEquals(
            setOf("Unknown sender", "Bank"), entries(AutoTab.Recent).map { it.title }.toSet()
        )
        gateway.get<GatewaySettings>().registrationInfo = null
    }

    class Contacts : ContentProvider() {
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?
        ): Cursor = MatrixCursor(projection!!).apply {
            addRow(arrayOf(if (uri.lastPathSegment == "+15555550100") "Ada Example" else "Bob 555-555-0101"))
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private companion object {
        val FORBIDDEN = listOf(
            "swordfish", "dinner", "confidential offer", "hi there", "hi again", "short code text",
            "482913", "771", "604118", "5555", "0100", "55501", "mallory",
            "http", "example.com", "127.0.0.1", "hook", "/fail", "whk_", "topsecret",
            "device-id", "token-88", "login99", "password",
        )
    }
}

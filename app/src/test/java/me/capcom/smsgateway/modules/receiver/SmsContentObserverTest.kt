package me.capcom.smsgateway.modules.receiver

import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.SmsInboxProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmsContentObserverTest {
    @get:Rule
    val gateway = GatewayRule()

    private lateinit var inbox: SmsInboxProvider
    private val state get() = gateway.get<StateStorage>()
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        inbox = SmsInboxProvider.install(gateway.context)
    }

    private fun saved() = runBlocking {
        gateway.get<IncomingMessagesService>().select(null, 0, Long.MAX_VALUE, 100, 0)
            .map { it.contentPreview }
    }

    @Test
    fun `equal texts without a sent time are different messages`() {
        inbox.add(SENDER, "ok", sentAt = 0, receivedAt = now)
        inbox.add(SENDER, "ok", sentAt = 0, receivedAt = now + 5_000)

        SmsContentObserver().processNewMessages()

        assertEquals(listOf("ok", "ok"), saved())
        assertEquals(2, state.smsLastProcessedID)
    }

    @Test
    fun `a message that failed is not passed over`() {
        inbox.add(SENDER, "one", now)
        inbox.add(SENDER, "two", now)
        inbox.add(SENDER, "three", now)
        var broken = true
        val seen = mutableListOf<String>()
        fun observer() = SmsContentObserver { message ->
            val text = (message as InboxMessage.Text).text
            check(text != "two" || !broken)
            seen += text
        }

        observer().processNewMessages()
        assertEquals(1, state.smsLastProcessedID)

        broken = false
        observer().processNewMessages()
        assertEquals(listOf("one", "two", "three"), seen)
        assertEquals(3, state.smsLastProcessedID)
    }

    @Test
    fun `a stopped gateway doesn't forward what arrived in the meantime`() {
        val orchestrator = gateway.get<OrchestratorService>()
        inbox.add(SENDER, "before", now)
        orchestrator.start(gateway.context, false)
        orchestrator.stop(gateway.context)
        inbox.add(SENDER, "while stopped", now)

        orchestrator.start(gateway.context, false)

        assertEquals(2, state.smsLastProcessedID)
        orchestrator.stop(gateway.context)
        assertEquals(emptyList<String>(), saved())
    }

    @Test
    fun `a killed process catches up`() {
        state.smsLastProcessedID = inbox.add(SENDER, "before", now)
        gateway.get<SettingsHelper>().active = true
        inbox.add(SENDER, "while killed", now)

        gateway.get<OrchestratorService>().start(gateway.context, true)
        val end = System.nanoTime() + 10_000_000_000
        while (saved().isEmpty() && System.nanoTime() < end) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            org.robolectric.shadows.ShadowLooper.getAllLoopers()
                .forEach { org.robolectric.Shadows.shadowOf(it).idle() }
            Thread.sleep(10)
        }

        assertEquals(listOf("while killed"), saved())
    }

    private companion object {
        const val SENDER = "+15555550100"
    }
}

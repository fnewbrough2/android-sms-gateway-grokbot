package me.capcom.smsgateway.modules.gateway.inbox

import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.gateway.GatewayApi
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InboxUploadWorkerTest {
    @get:Rule
    val gateway = GatewayRule()

    private val repository get() = gateway.get<InboxUploadRepository>()
    private val uploaded = mutableListOf<String>()
    private var respond: (String) -> Int = { 201 }

    @Before
    fun setUp() {
        PreferencesStorage(gateway.get(), "gateway").set("cloud_url", gateway.url("/mobile"))
        gateway.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body!!.utf8()
                val code = respond(body)
                if (code < 300) uploaded += body
                return MockResponse(code = code)
            }
        }
    }

    private fun register() {
        gateway.get<GatewaySettings>().registrationInfo =
            GatewayApi.DeviceRegisterResponse("device", "token", "login", null)
    }

    private suspend fun add(vararg ids: String) = ids.forEach {
        repository.enqueue(it, "SMS", "sender", null, null, 1_000, "content", null)
    }

    private suspend fun run() =
        TestListenableWorkerBuilder<InboxUploadWorker>(gateway.context).build().doWork()

    private suspend fun pending() = repository.getPending().map { it.messageId }

    @Test
    fun `messages stay queued while the server has a problem`() = runBlocking {
        register()
        add("m1", "m2")

        for (code in listOf(500, 503, 401, 403, 408, 429)) {
            respond = { code }
            assertEquals("HTTP $code", Result.retry(), run())
            assertEquals("HTTP $code", listOf("m1", "m2"), pending())
        }

        respond = { 201 }
        assertEquals(Result.success(), run())
        assertEquals(emptyList<String>(), pending())
        assertEquals(1, uploaded.size)
    }

    @Test
    fun `an unreachable server loses nothing`() = runBlocking {
        register()
        add("m1")
        PreferencesStorage(gateway.get(), "gateway").set("cloud_url", "http://127.0.0.1:1/mobile")

        assertEquals(Result.retry(), run())
        assertEquals(listOf("m1"), pending())
    }

    @Test
    fun `only the message that the server refuses is dropped`() = runBlocking {
        register()
        add("m1", "bad", "m2")
        respond = { if ("bad" in it) 400 else 201 }

        assertEquals(Result.success(), run())

        assertEquals(emptyList<String>(), pending())
        assertEquals(listOf(true, true), listOf("m1", "m2").map { id -> uploaded.any { id in it } })
    }

    @Test
    fun `messages wait for the registration`() = runBlocking {
        add("m1")

        assertEquals(Result.success(), run())
        assertEquals(listOf("m1"), pending())
        assertEquals(0, gateway.server.requestCount)
    }
}

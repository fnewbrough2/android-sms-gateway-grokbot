package me.capcom.smsgateway.modules.webhooks.db

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.webhooks.WebhookPayloadStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebhookQueueRepositoryTest {

    private val payloads =
        WebhookPayloadStorage(ApplicationProvider.getApplicationContext())

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class FakeWebhookQueueDao : WebhookQueueDao {
        val allEntries = mutableListOf<WebhookQueueEntity>()
        val filteredLiveData = MutableLiveData<List<WebhookQueueEntity>>(emptyList())
        var statisticsResult = WebhookQueueStatistics(0, 0, 0, 0, 0, 0)
        var lastFilteredStatus: String? = null
        var lastFilteredLimit: Int = 0

        override fun selectLastFiltered(
            limit: Int,
            status: String?
        ): LiveData<List<WebhookQueueEntity>> {
            lastFilteredStatus = status
            lastFilteredLimit = limit
            val filtered = if (status == null) allEntries else allEntries.filter { it.status.value == status }
            filteredLiveData.value = filtered.take(limit)
            return filteredLiveData
        }

        override suspend fun getQueueStatistics(): WebhookQueueStatistics {
            return statisticsResult
        }

        override suspend fun insertWebhook(webhook: WebhookQueueEntity) = TODO()
        override suspend fun getById(id: String): WebhookQueueEntity = TODO()
        override suspend fun findById(id: String): WebhookQueueEntity? = TODO()
        override suspend fun getNextAttemptTime(): Long? = TODO()
        override suspend fun getDueDestinations(now: Long): List<String> = TODO()
        override suspend fun getNextDue(destination: String, now: Long): WebhookQueueEntity? = TODO()

        override suspend fun markAsProcessing(id: String): Int = TODO()
        override suspend fun markAsFailed(
            id: String,
            nextAttempt: Long,
            error: String?,
            httpCode: Int?,
            latencyMs: Long,
            attemptedAt: Long
        ) = TODO()

        override suspend fun markAsCompleted(
            id: String,
            httpCode: Int?,
            latencyMs: Long,
            attemptedAt: Long
        ) = TODO()

        override suspend fun markAsPermanentlyFailed(
            id: String,
            error: String?,
            httpCode: Int?,
            latencyMs: Long,
            attemptedAt: Long
        ) = TODO()

        override suspend fun postpone(destination: String, until: Long) = TODO()
        override suspend fun getDepth(since: Long): WebhookQueueDepth = TODO()
        override suspend fun getBotActivity(since: Long): List<BotActivity> = TODO()
        override suspend fun getUnsentMessages(targetId: String, limit: Int): List<WebhookQueueEntity> = TODO()
        override suspend fun getNextUnsentMessageTime(): Long? = TODO()
        override suspend fun deletePending(ids: List<String>): Int = TODO()
        override suspend fun getAttemptsSince(destination: String, since: Long): List<Long> = TODO()
        override suspend fun requeue(id: String, now: Long): Int = TODO()
        override suspend fun requeueAllFailed(now: Long): Int = TODO()
        override suspend fun getOldEntryIds(cutoffTime: Long): List<String> = TODO()
        override suspend fun cleanupOldEntries(ids: List<String>) = TODO()
        override fun observeLastDeliveries(): Flow<List<LastDelivery>> = emptyFlow()
        override suspend fun recoverInterrupted() = TODO()
    }

    @Test
    fun selectLast_passesStatusValueAndBoundedLimit() {
        val dao = FakeWebhookQueueDao()
        dao.allEntries.addAll(
            listOf(
                WebhookQueueEntity(id = "1", url = "u", payload = "p", status = WebhookStatus.FAILED),
                WebhookQueueEntity(id = "2", url = "u", payload = "p", status = WebhookStatus.PENDING)
            )
        )
        val repository = WebhookQueueRepository(dao, payloads)

        repository.selectLast(50, WebhookStatus.FAILED)

        assertEquals("failed", dao.lastFilteredStatus)
        assertEquals(50, dao.lastFilteredLimit)
    }

    @Test
    fun selectLast_nullStatus_passesNullToDao() {
        val dao = FakeWebhookQueueDao()
        val repository = WebhookQueueRepository(dao, payloads)

        repository.selectLast(100, null)

        assertNull(dao.lastFilteredStatus)
    }

    @Test
    fun getQueueStatistics_delegatesToDao() = runBlocking {
        val dao = FakeWebhookQueueDao()
        val expected = WebhookQueueStatistics(
            total = 10,
            pending = 2,
            processing = 1,
            failed = 3,
            permanentlyFailed = 1,
            completed = 3
        )
        dao.statisticsResult = expected
        val repository = WebhookQueueRepository(dao, payloads)

        assertEquals(expected, repository.getQueueStatistics())
    }

    @Test
    fun canRetry_allowsBelowMaxRetries() {
        val entity = WebhookQueueEntity(
            id = "1",
            url = "https://example.com",
            payload = "file:1",
            retryCount = 2,
            status = WebhookStatus.FAILED
        )

        assertTrue(entity.canRetry(maxRetries = 3))
    }

    @Test
    fun canRetry_deniesAtMaxRetries() {
        val entity = WebhookQueueEntity(
            id = "1",
            url = "https://example.com",
            payload = "file:1",
            retryCount = 3,
            status = WebhookStatus.FAILED
        )

        assertFalse(entity.canRetry(maxRetries = 3))
    }

    @Test
    fun canRetry_deniesPermanentlyFailed() {
        val entity = WebhookQueueEntity(
            id = "1",
            url = "https://example.com",
            payload = "file:1",
            retryCount = 0,
            status = WebhookStatus.PERMANENTLY_FAILED
        )

        assertFalse(entity.canRetry(maxRetries = 3))
    }

    @Test
    fun canRetry_defaultsToThreeMaxRetries() {
        val entity = WebhookQueueEntity(
            id = "1",
            url = "https://example.com",
            payload = "file:1",
            retryCount = 3,
            status = WebhookStatus.FAILED
        )

        assertFalse(entity.canRetry())

        val entityBelowDefault = entity.copy(retryCount = 2)
        assertTrue(entityBelowDefault.canRetry())
    }

    @Test
    fun statusDisplayName_mapsAllStatuses() {
        assertEquals("Pending", WebhookStatus.PENDING.displayName)
        assertEquals("Processing", WebhookStatus.PROCESSING.displayName)
        assertEquals("Completed", WebhookStatus.COMPLETED.displayName)
        assertEquals("Failed", WebhookStatus.FAILED.displayName)
        assertEquals("Permanently Failed", WebhookStatus.PERMANENTLY_FAILED.displayName)
    }
}

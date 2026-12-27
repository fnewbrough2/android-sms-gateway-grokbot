package me.capcom.smsgateway.testing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import me.capcom.smsgateway.appModules
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.modules.secrets.SecretCipher
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.rules.ExternalResource
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.concurrent.TimeUnit

/** The real object graph, database and HTTP client, with a receiver on this machine. */
class GatewayRule : ExternalResource() {
    val context: Context by lazy { ApplicationProvider.getApplicationContext() }
    val server = MockWebServer()

    /** Only the delivery queue uses this clock. */
    var now = System.currentTimeMillis()

    var jitter: (Long) -> Long = { 0 }

    lateinit var koin: Koin
        private set

    inline fun <reified T : Any> get(): T = koin.get()

    override fun before() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        server.start()
        koin = startKoin {
            androidContext(context)
            modules(appModules)
            modules(module {
                single<SecretCipher> { TestCipher() }
                single { WebhookQueueRepository(get(), get(), jitter = { jitter(it) }) { now } }
            })
        }.koin
    }

    override fun after() {
        koin.get<AppDatabase>().close()
        stopKoin()
        server.close()
    }

    fun url(path: String) = "http://127.0.0.1:${server.port}$path"

    fun addTarget(
        path: String = "/bot",
        secret: String = SECRET,
        change: WebhookTarget.() -> WebhookTarget = { this },
    ): WebhookTarget {
        val targets = get<WebhookTargetsService>()
        return targets.save(targets.newTarget().copy(name = path, url = url(path)).change(), secret)
    }

    /** Makes every message fail after it was saved, like a full or damaged database. */
    fun breakRouting(broken: Boolean) {
        val (from, to) = if (broken) "routing_rule" to "gone" else "gone" to "routing_rule"
        get<AppDatabase>().openHelper.writableDatabase.execSQL("ALTER TABLE $from RENAME TO $to")
    }

    fun takeRequest(): RecordedRequest = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) {
        "No request arrived"
    }

    companion object {
        const val SECRET = "whk_7f3a9c"
    }
}

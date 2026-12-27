package me.capcom.smsgateway.helpers

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class SSEManager(
    private val url: String,
    private val tokenProvider: () -> String?,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    // The server sends an SSE keepalive every 15s by default. OkHttp's read timeout
    // is per-read, so 60s (four missed keepalives) turns a silently dead stream
    // (VPN/proxy drops without FIN/RST) into onFailure and lets the reconnect run.
    private val client = OkHttpClient.Builder()
        .readTimeout(SILENCE_MILLIS, TimeUnit.MILLISECONDS)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val body = response.body
            val source = object : ForwardingSource(body.source()) {
                override fun read(sink: Buffer, byteCount: Long) =
                    super.read(sink, byteCount).also { lastReadAt = clock() }
            }
            response.newBuilder()
                .body(source.buffer().asResponseBody(body.contentType(), body.contentLength()))
                .build()
        }
        .build()
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    @Volatile
    private var eventSource: EventSource? = null

    // Credentials of the live stream. A repeated connect() for the same account reuses
    // the running stream instead of opening a second one, while an account replacement
    // (different credentials) still takes effect.
    @Volatile
    private var connectedToken: String? = null

    // Marks the connection the event callbacks belong to. A connection is deactivated
    // before it is closed, so the failure OkHttp reports for a cancelled stream is
    // ignored instead of scheduling a reconnect that would kill the live stream.
    @Volatile
    private var connection: AtomicBoolean? = null

    private val lock = Any()

    @Volatile
    private var lastReadAt = 0L

    private var reconnectAttempts = 0

    // How often in a row the server refused the token.
    private var refusals = 0
    private var retry: Job? = null
    private val isDisconnecting = AtomicBoolean(false)

    // Event callbacks
    var onEvent: ((type: String?, data: String) -> Unit)? = null
    var onConnected: (() -> Unit)? = null
    var onError: ((Throwable?) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    /** The server refused the token, with the HTTP status. Called once until it accepts one. */
    var onRefused: ((Int) -> Unit)? = null

    /** The coroutine that reconnects stands still while the phone sleeps, so the owner can wake it. */
    var onRetryScheduled: ((delayMillis: Long) -> Unit)? = null

    fun connect() {
        isDisconnecting.set(false)
        val token = tokenProvider() ?: return disconnect()

        synchronized(lock) {
            // Exactly one live stream: reuse the running one for the same credentials.
            // A second stream would deliver every cloud command twice.
            if (eventSource != null && connectedToken == token) return
            retry?.cancel()
            retry = null
        }

        scope.launch {
            val active = AtomicBoolean(true)
            try {
                val request = Request.Builder()
                    .url(url)
                    .apply {
                        header("Authorization", "Bearer $token")
                    }
                    .build()

                val source = EventSources.createFactory(client)
                    .newEventSource(request, object : EventSourceListener() {
                        override fun onOpen(eventSource: EventSource, response: Response) {
                            if (isDisconnecting.get() || !active.get()) return
                            Log.d(TAG, "SSE connected")
                            synchronized(lock) {
                                reconnectAttempts = 0
                                refusals = 0
                            }
                            onConnected?.invoke()
                        }

                        override fun onEvent(
                            eventSource: EventSource,
                            id: String?,
                            type: String?,
                            data: String
                        ) {
                            if (isDisconnecting.get() || !active.get()) return
                            Log.d(TAG, "Event received: $type - $data")
                            onEvent?.invoke(type, data)
                        }

                        override fun onClosed(eventSource: EventSource) {
                            if (isDisconnecting.get() || !active.get()) return
                            Log.d(TAG, "SSE connection closed")
                            // The attempt is over: deactivate it, so an attempt that is
                            // still publishing drops the closed source instead of
                            // storing it as the live stream.
                            synchronized(lock) { active.set(false) }
                            onClosed?.invoke()
                            scheduleReconnect(active)
                        }

                        override fun onFailure(
                            eventSource: EventSource,
                            t: Throwable?,
                            response: Response?
                        ) {
                            if (isDisconnecting.get() || !active.get()) return
                            Log.e(TAG, "SSE error", t)
                            // The attempt is over: deactivate it, so an attempt that is
                            // still publishing drops the failed source instead of
                            // storing it as the live stream.
                            synchronized(lock) { active.set(false) }
                            onError?.invoke(t)
                            scheduleReconnect(active, response?.code)
                        }
                    })

                synchronized(lock) {
                    // The attempt failed or closed before it could be published, or the
                    // credentials changed while it was in flight: it is stale, and
                    // storing it would block the reconnect with a dead stream.
                    if (!active.get() || tokenProvider() != token) {
                        source.cancel()
                        return@launch
                    }

                    // Close the previous stream before publishing the new one, so a
                    // repeated connect() can never leave two streams running.
                    connection?.set(false)
                    connection = active
                    eventSource?.cancel()
                    eventSource = source
                    connectedToken = token
                    lastReadAt = clock()
                }

                // This body has no suspension point, so disconnect()'s
                // cancelChildren() cannot stop it once started: it may store the
                // stream after teardown already cleared the field. Store first,
                // then verify — paired with disconnect() setting the flag before
                // it grabs the field, one of the two always cancels the loser.
                if (isDisconnecting.get()) {
                    synchronized(lock) {
                        if (eventSource === source) {
                            eventSource = null
                            connection = null
                            connectedToken = null
                        }
                    }
                    active.set(false)
                    source.cancel()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Connection failed", e)
                scheduleReconnect(active)
            }
        }
    }

    fun disconnect() {
        isDisconnecting.set(true)
        // Kill delayed reconnects and in-flight launches FIRST: this teardown must
        // never be scheduled as a child, because cancelChildren() would cancel it
        // before it runs and leave the authenticated stream alive.
        scope.coroutineContext.cancelChildren()
        val source = synchronized(lock) {
            retry = null
            reconnectAttempts = 0
            refusals = 0
            connection?.set(false)
            connection = null
            val current = eventSource
            eventSource = null
            connectedToken = null
            current
        }
        source?.cancel()
    }

    /**
     * Replaces a stream that has been quiet for too long. The read timeout doesn't count the time
     * the phone sleeps, so a connection that died during sleep would stay unnoticed.
     */
    fun reconnectIfSilent() {
        synchronized(lock) {
            if (eventSource == null || clock() - lastReadAt < SILENCE_MILLIS) return
            connection?.let(::drop)
        }
        connect()
    }

    /** Doesn't wait any longer, for when the network is back. A refused token still has to wait. */
    fun retryNow() {
        synchronized(lock) {
            if (retry == null || refusals > 0) return
            reconnectAttempts = 0
        }
        connect()
    }

    private fun drop(active: AtomicBoolean) {
        // A newer connection may already be live.
        if (connection !== active) return
        active.set(false)
        connection = null
        eventSource?.cancel()
        eventSource = null
        connectedToken = null
    }

    private fun scheduleReconnect(active: AtomicBoolean, status: Int? = null) {
        val isRefused = status == 401 || status == 403
        val delay = synchronized(lock) {
            if (isDisconnecting.get()) return
            drop(active)

            val delay = if (isRefused) {
                retryDelay(++refusals, REFUSED_FIRST_MILLIS, REFUSED_MAX_MILLIS)
            } else {
                refusals = 0
                retryDelay(++reconnectAttempts, FIRST_MILLIS, MAX_MILLIS)
            }
            Log.d(TAG, "Reconnecting in ${delay}ms")
            retry?.cancel()
            retry = scope.launch {
                kotlinx.coroutines.delay(delay)
                connect()
            }
            delay
        }
        if (isRefused && refusals == 1) onRefused?.invoke(status)
        onRetryScheduled?.invoke(delay)
    }

    companion object {
        const val TAG = "SSEManager"

        private const val SILENCE_MILLIS = 60_000L
        private const val FIRST_MILLIS = 5_000L
        private const val MAX_MILLIS = 5 * 60_000L
        private const val REFUSED_FIRST_MILLIS = 5 * 60_000L
        private const val REFUSED_MAX_MILLIS = 6 * 60 * 60_000L

        /** Doubles with every attempt, plus up to 20% so that phones don't come back all at once. */
        internal fun retryDelay(
            attempt: Int, first: Long, max: Long, random: Double = Random.nextDouble()
        ): Long {
            val delay = (first shl (attempt - 1).coerceIn(0, 20)).coerceAtMost(max)
            return delay + (delay * 0.2 * random).toLong()
        }
    }
}

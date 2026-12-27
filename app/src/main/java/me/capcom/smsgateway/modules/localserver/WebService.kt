package me.capcom.smsgateway.modules.localserver

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import io.ktor.http.HttpStatusCode
import io.ktor.http.toHttpDate
import io.ktor.serialization.gson.gson
import io.ktor.server.application.call
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.basic
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.date.GMTDate
import me.capcom.smsgateway.R
import me.capcom.smsgateway.domain.HealthResponse
import me.capcom.smsgateway.extensions.configure
import me.capcom.smsgateway.modules.health.HealthService
import me.capcom.smsgateway.modules.health.domain.Status
import me.capcom.smsgateway.modules.localserver.auth.JwtService
import me.capcom.smsgateway.modules.localserver.routes.AuthRoutes
import me.capcom.smsgateway.modules.localserver.routes.DeviceRoutes
import me.capcom.smsgateway.modules.localserver.routes.DocsRoutes
import me.capcom.smsgateway.modules.localserver.routes.InboxRoutes
import me.capcom.smsgateway.modules.localserver.routes.LogsRoutes
import me.capcom.smsgateway.modules.localserver.routes.MessagesRoutes
import me.capcom.smsgateway.modules.localserver.routes.WebhooksRoutes
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.services.ForegroundServices
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.security.MessageDigest
import kotlin.concurrent.thread

class WebService : Service() {

    private val settings: LocalServerSettings by inject()
    private val notificationsService: NotificationsService by inject()
    private val healthService: HealthService by inject()
    private val logsService: LogsService by inject()
    private val foregroundServices: ForegroundServices by inject()
    private val jwtService: JwtService by lazy { JwtService(get(), get(), get(), get()) }

    private val wakeLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).run {
            newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, this.javaClass.name)
        }
    }
    private val wifiLock: WifiManager.WifiLock by lazy {
        (getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(
            WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            this.javaClass.name
        )
    }

    private val server by lazy {
        embeddedServer(
            Netty,
            port = port,
            watchPaths = emptyList(),
        ) {
            install(Authentication) {
                basic("auth-basic") {
                    realm = "Access to SMS Gateway"
                    validate { credentials ->
                        // Both are always compared, so the time tells nothing about either.
                        val isValid = isSame(credentials.name, username) and
                                isSame(credentials.password, password)
                        if (isValid) UserIdPrincipal(credentials.name) else null
                    }
                }
                jwt("auth-jwt") {
                    realm = "Access to SMS Gateway"
                    verifier { jwtService.verifier() }
                    validate { credential ->
                        val tokenId = credential.payload.id ?: return@validate null
                        if (jwtService.isTokenRevoked(tokenId)) {
                            return@validate null
                        }

                        JWTPrincipal(credential.payload)
                    }
                }
            }
            install(ContentNegotiation) {
                gson {
                    if (me.capcom.smsgateway.BuildConfig.DEBUG) {
                        setPrettyPrinting()
                    }
                    configure()
                }
            }
            install(StatusPages) {
                exception<Throwable> { call, cause ->
                    call.respond(
                        when (cause) {
                            is IllegalArgumentException -> HttpStatusCode.BadRequest
                            is BadRequestException -> HttpStatusCode.BadRequest
                            is NotFoundException -> HttpStatusCode.NotFound
                            else -> HttpStatusCode.InternalServerError
                        },
                        mapOf("message" to cause.description)
                    )
                }
            }
            install(createApplicationPlugin(name = "DateHeader") {
                onCall { call ->
                    call.response.header(
                        "Date",
                        GMTDate(null).toHttpDate()
                    )
                }
            })
            routing {
                get("/health") {
                    val healthResult = healthService.healthCheck()
                    call.respond(
                        when (healthResult.status) {
                            Status.FAIL -> HttpStatusCode.InternalServerError
                            Status.WARN -> HttpStatusCode.OK
                            Status.PASS -> HttpStatusCode.OK
                        },
                        HealthResponse(healthResult)
                    )
                }
                authenticate("auth-basic", "auth-jwt") {
                    get("/") {
                        call.respond(mapOf("status" to "ok", "model" to Build.MODEL))
                    }
                    DeviceRoutes(applicationContext, get(), get()).let {
                        route("/device") {
                            it.register(this)
                        }
                        route("/devices") {
                            it.register(this)
                        }
                    }
                    MessagesRoutes(applicationContext, get(), get(), get(), get()).let {
                        route("/message") {
                            it.register(this)
                        }
                        route("/messages") {
                            it.register(this)
                        }
                    }
                    InboxRoutes(applicationContext, get(), get(), get(), get()).let {
                        route("/inbox") {
                            it.register(this)
                        }
                    }
                    WebhooksRoutes(get(), get()).let {
                        route("/webhook") {
                            it.register(this)
                        }
                        route("/webhooks") {
                            it.register(this)
                        }
                    }

                    route("/logs") {
                        LogsRoutes(get()).register(this)
                    }
                    route("/settings") {
                        me.capcom.smsgateway.modules.localserver.routes.SettingsRoutes(get())
                            .register(this)
                    }
                    route("/docs") {
                        DocsRoutes(get()).register(this)
                    }
                    route("/auth") {
                        AuthRoutes(jwtService, get()).register(this)
                    }
                }
            }
        }
    }

    private val port = settings.port
    private val username = settings.username
    private val password = settings.password
    private var startFailed = false

    override fun onCreate() {
        super.onCreate()

        wakeLock.acquire()
        wifiLock.acquire()

        try {
            server.start()
            status.postValue(true)
        } catch (e: Exception) {
            logsService.insert(
                LogEntry.Priority.ERROR,
                "localserver",
                "Local server failed to start on port $port",
                mapOf("error" to e.toString())
            )
            // The service still has to enter the foreground once before it may stop.
            startFailed = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notificationsService.makeNotification(
            this,
            NotificationsService.NOTIFICATION_ID_LOCAL_SERVICE,
            getString(
                R.string.sms_gateway_is_running_on_port,
                port
            )
        )

        val promoted = foregroundServices.promote(
            this,
            NotificationsService.NOTIFICATION_ID_LOCAL_SERVICE,
            notification,
            ForegroundServices.TYPE_CONNECTED_DEVICE,
        )

        if (promoted && startFailed) stopSelf()

        return if (promoted && !startFailed) START_STICKY else START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onTimeout(startId: Int) {
        foregroundServices.onTimeout(this, 0)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        foregroundServices.onTimeout(this, fgsType)
    }

    override fun onDestroy() {
        wifiLock.release()
        wakeLock.release()
        thread { server.stop() }

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)

        status.postValue(false)

        super.onDestroy()
    }

    companion object : KoinComponent {
        private val status = MutableLiveData<Boolean>(false)
        val STATUS: LiveData<Boolean> = status

        fun start() {
            get<ForegroundServices>().start(WebService::class.java)
        }

        fun stop() {
            get<ForegroundServices>().stop(WebService::class.java)
        }
    }
}

private fun isSame(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

private val Throwable.description: String
    get() {
        return (localizedMessage ?: message ?: toString()) +
                (cause?.let { ": " + it.description } ?: "")
    }

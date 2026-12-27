package me.capcom.smsgateway.modules.orchestrator

import android.content.Context
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.device.DeviceService
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.localserver.LocalServerService
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.messages.MessagesService
import me.capcom.smsgateway.modules.ping.PingService
import me.capcom.smsgateway.modules.rcs.ListenerRecoveryWorker
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.rcs.RcsSettings
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.payload.AppStartedPayload

class OrchestratorService(
    private val messagesSvc: MessagesService,
    private val incomingSvc: IncomingMessagesService,
    private val gatewaySvc: GatewayService,
    private val localServerSvc: LocalServerService,
    private val webHooksSvc: WebHooksService,
    private val receiverService: ReceiverService,
    private val pingSvc: PingService,
    private val logsSvc: LogsService,
    private val deviceService: DeviceService,
    private val settings: SettingsHelper,
    private val rcsSettings: RcsSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningLiveData = MutableLiveData(false)

    @Volatile
    var isRunning = false
        private set

    /** True while the gateway forwards messages, whichever outbound modes are enabled. */
    val running: LiveData<Boolean> = runningLiveData

    /**
     * @param autostart true for starts the user did not ask for (process start, boot). They only
     * resume a gateway that starts on boot or that was running when the process went away.
     */
    @Synchronized
    fun start(context: Context, autostart: Boolean) {
        if (autostart && !settings.autostart && !settings.active) {
            return
        }
        // Boot creates the process and then delivers the broadcast, so this runs twice.
        if (autostart && isRunning) {
            return
        }

        // A process that was killed catches up on what it missed. A gateway the user had stopped
        // must not forward what arrived in the meantime.
        val wasStopped = !settings.active
        if (wasStopped) rcsSettings.ignoreBefore = System.currentTimeMillis()
        settings.active = true
        setRunning(true)

        logsSvc.start(context)
        messagesSvc.start(context)
        incomingSvc.start(context)
        webHooksSvc.start(context)
        deviceService.start(context)
        gatewaySvc.start(context)

        localServerSvc.start(context)
        pingSvc.start(context)

        MessagesNotificationListener.ensureBound(context)
        ListenerRecoveryWorker.start(context)

        try {
            if (wasStopped) receiverService.skipStored()
            receiverService.start(context)
        } catch (e: Throwable) {
            logsSvc.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Can't register receiver",
                mapOf("error" to e.toString())
            )
        }

        val simCards = SubscriptionsHelper.getActiveSimCards(context)
        scope.launch {
            webHooksSvc.emit(
                context,
                WebHookEvent.AppStarted,
                AppStartedPayload(simCards)
            )
        }
    }

    @Synchronized
    fun stop(context: Context) {
        settings.active = false
        setRunning(false)

        ListenerRecoveryWorker.stop(context)
        receiverService.stop(context)
        pingSvc.stop(context)
        localServerSvc.stop(context)

        gatewaySvc.stop(context)
        webHooksSvc.stop(context)
        messagesSvc.stop(context)
        incomingSvc.stop(context)
        logsSvc.stop(context)
        deviceService.stop(context)
    }

    private fun setRunning(value: Boolean) {
        isRunning = value
        if (Looper.myLooper() == Looper.getMainLooper()) runningLiveData.value = value
        else runningLiveData.postValue(value)
    }
}

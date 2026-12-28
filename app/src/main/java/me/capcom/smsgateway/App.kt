package me.capcom.smsgateway

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import healthModule
import me.capcom.smsgateway.data.dbModule
import me.capcom.smsgateway.helpers.LocaleHelper
import me.capcom.smsgateway.modules.auto.AutoVoiceChat
import me.capcom.smsgateway.modules.auto.autoModule
import me.capcom.smsgateway.modules.avatars.avatarsModule
import me.capcom.smsgateway.modules.voice.voiceModule
import me.capcom.smsgateway.modules.connection.connectionModule
import me.capcom.smsgateway.modules.device.deviceModule
import me.capcom.smsgateway.modules.encryption.encryptionModule
import me.capcom.smsgateway.modules.events.eventBusModule
import me.capcom.smsgateway.modules.filter.filterModule
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gbconfig.gbConfigModule
import me.capcom.smsgateway.modules.incoming.incomingModule
import me.capcom.smsgateway.modules.localserver.localserverModule
import me.capcom.smsgateway.modules.logs.logsModule
import me.capcom.smsgateway.modules.messages.messagesModule
import me.capcom.smsgateway.modules.mms.mmsModule
import me.capcom.smsgateway.modules.notifications.notificationsModule
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.orchestrator.orchestratorModule
import me.capcom.smsgateway.modules.ping.pingModule
import me.capcom.smsgateway.modules.rcs.rcsModule
import me.capcom.smsgateway.modules.receiver.receiverModule
import me.capcom.smsgateway.modules.secrets.secretsModule
import me.capcom.smsgateway.modules.services.servicesModule
import me.capcom.smsgateway.modules.settings.settingsModule
import me.capcom.smsgateway.modules.setup.setupModule
import me.capcom.smsgateway.modules.targets.targetsModule
import me.capcom.smsgateway.modules.webhooks.webhooksModule
import me.capcom.smsgateway.receivers.EventsReceiver
import me.capcom.smsgateway.ui.grokbot.grokBotUiModule
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin

val appModules = listOf(
    eventBusModule,
    settingsModule,
    dbModule,
    logsModule,
    notificationsModule,
    mmsModule,
    messagesModule,
    incomingModule,
    receiverModule,
    encryptionModule,
    me.capcom.smsgateway.modules.gateway.gatewayModule,
    healthModule,
    webhooksModule,
    localserverModule,
    pingModule,
    connectionModule,
    orchestratorModule,
    servicesModule,
    secretsModule,
    targetsModule,
    filterModule,
    rcsModule,
    avatarsModule,
    voiceModule,
    autoModule,
    setupModule,
    gbConfigModule,
    grokBotUiModule,
    deviceModule,
)

open class App : Application() {
    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base?.let { LocaleHelper.onAttach(it) })
    }

    override fun onCreate() {
        super.onCreate()

        startKoin {
            androidLogger()
            androidContext(this@App)
            modules(appModules)
        }

        // First, because other modules write their own settings as soon as they are created.
        val isNewInstall = get<SharedPreferences>().all.isEmpty()
        get<GatewaySettings>().settleDefault(isNewInstall)

        Thread.setDefaultUncaughtExceptionHandler(
            GlobalExceptionHandler(
                Thread.getDefaultUncaughtExceptionHandler()!!,
                get()
            )
        )

        instance = this

        EventsReceiver.register(this)

        get<OrchestratorService>().start(this, true)
        get<AutoVoiceChat>().dismissIfCarGone()
    }

    val gatewayService: GatewayService by inject()

    companion object {
        lateinit var instance: App
            private set
    }
}

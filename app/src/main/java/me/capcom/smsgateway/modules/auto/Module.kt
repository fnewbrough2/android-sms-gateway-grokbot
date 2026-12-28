package me.capcom.smsgateway.modules.auto

import me.capcom.smsgateway.modules.settings.PreferencesStorage
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val autoModule = module {
    factory { AutoStatusSettings(PreferencesStorage(get(), AutoStatusSettings.PREFIX)) }
    factory { AutoVoiceSettings(PreferencesStorage(get(), AutoVoiceSettings.PREFIX), get()) }
    singleOf(::AutoStatusLibrary)
    single { AutoReplyRelayClient() }
    single { AutoVoiceWebhook(get(), get(), get()) }
    singleOf(::AutoVoiceNotifications)
    singleOf(::AutoVoiceChat)
}

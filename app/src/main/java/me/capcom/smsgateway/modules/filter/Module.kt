package me.capcom.smsgateway.modules.filter

import me.capcom.smsgateway.modules.settings.PreferencesStorage
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val filterModule = module {
    factory { FilterSettings(PreferencesStorage(get(), "filter")) }
    single { OutboundEchoGuard() }
    singleOf(::WebhookFilterRulesService)
}

package me.capcom.smsgateway.modules.rcs

import me.capcom.smsgateway.modules.settings.PreferencesStorage
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val rcsModule = module {
    factory { RcsSettings(PreferencesStorage(get(), "rcs")) }
    singleOf(::SenderResolver)
    singleOf(::RcsMonitor)
    single {
        RcsMessagesService(
            get(), get(), get(), get(), get(), get(), get(), get(),
            replies = get(),
        )
    }
}

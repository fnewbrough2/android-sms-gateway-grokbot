package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.gbconfig.sync.ConfigDownloader
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigFolder
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSync
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSyncSettings
import me.capcom.smsgateway.modules.gbconfig.sync.StandardFolder
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val gbConfigModule = module {
    factoryOf(::ConfigImporter)
    factoryOf(::GbConfigWriter)
    factory { ConfigSyncSettings(PreferencesStorage(get(), "config_sync"), get()) }
    factoryOf(::ConfigFolder)
    singleOf(::StandardFolder)
    factoryOf(::ConfigSync)
    single { ConfigDownloader() }
}

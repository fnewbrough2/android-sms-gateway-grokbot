package me.capcom.smsgateway.ui.grokbot

import me.capcom.smsgateway.ui.grokbot.configexport.ConfigExportViewModel
import me.capcom.smsgateway.ui.grokbot.configimport.ConfigImportViewModel
import me.capcom.smsgateway.ui.grokbot.configsync.ConfigSyncViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val grokBotUiModule = module {
    viewModelOf(::BotDirectoryViewModel)
    viewModel { ConfigSyncViewModel(get(), get(), get()) }
    viewModel { ConfigImportViewModel(get(), get(), get()) }
    viewModel { ConfigExportViewModel(get(), get()) }
}

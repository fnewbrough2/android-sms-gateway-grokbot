package me.capcom.smsgateway.modules.logs

import me.capcom.smsgateway.modules.logs.repositories.LogsRepository
import me.capcom.smsgateway.modules.logs.vm.LogsViewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val logsModule = module {
    singleOf(::LogsRepository)
    singleOf(::LogsService)
    viewModelOf(::LogsViewModel)
}

val NAME = "logs"
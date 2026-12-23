package me.capcom.smsgateway.modules.setup

import org.koin.core.module.dsl.factoryOf
import org.koin.dsl.module

val setupModule = module {
    factoryOf(::DeviceSetup)
}

package me.capcom.smsgateway.modules.targets

import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val targetsModule = module {
    singleOf(::WebhookTargetsService)
}

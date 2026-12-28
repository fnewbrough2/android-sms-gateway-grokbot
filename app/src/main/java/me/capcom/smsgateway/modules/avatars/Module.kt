package me.capcom.smsgateway.modules.avatars

import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val avatarsModule = module {
    singleOf(::BotAvatars)
}

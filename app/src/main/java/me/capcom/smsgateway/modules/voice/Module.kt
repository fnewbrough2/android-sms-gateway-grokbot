package me.capcom.smsgateway.modules.voice

import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val voiceModule = module {
    singleOf(::BotVoiceIntros)
}

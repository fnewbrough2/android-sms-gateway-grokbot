package me.capcom.smsgateway.modules.targets

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.domain.MessageContent
import me.capcom.smsgateway.modules.messages.MessagesService
import me.capcom.smsgateway.modules.messages.data.Message
import me.capcom.smsgateway.modules.messages.data.SendParams
import me.capcom.smsgateway.modules.messages.data.SendRequest
import me.capcom.smsgateway.modules.routing.ConversationReplyRegistry
import me.capcom.smsgateway.modules.routing.DirectReplyService
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.MmsThreadLinks
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import java.util.Date

val targetsModule = module {
    singleOf(::WebhookTargetsService)
    singleOf(::RoutingRulesService)
    single { ConversationReplyRegistry() }
    single { MmsThreadLinks(PreferencesStorage(get(), "routing")) }
    single {
        val messages = get<MessagesService>()
        DirectReplyService(get(), get(), get()) { phone, text ->
            messages.enqueueMessage(
                SendRequest(
                    EntitySource.Local,
                    Message(
                        id = NanoIdUtils.randomNanoId(),
                        content = MessageContent.Text(text),
                        phoneNumbers = listOf(phone),
                        isEncrypted = false,
                        createdAt = Date(),
                    ),
                    SendParams(
                        withDeliveryReport = true,
                        skipPhoneValidation = false,
                        simNumber = null,
                        validUntil = null,
                        scheduleAt = null,
                        priority = null,
                    ),
                )
            )
        }
    }
}

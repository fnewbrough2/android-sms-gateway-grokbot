package me.capcom.smsgateway.modules.webhooks

import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.delivery.AutoReplyService
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryBudget
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookCredentials
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSender
import me.capcom.smsgateway.modules.webhooks.vm.WebhookQueueViewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val webhooksModule = module {
    singleOf(::WebHooksService)
    single { WebhookQueueRepository(get(), get()) }
    singleOf(::WebhookPayloadStorage)
    single { WebhookSender() }
    singleOf(::WebhookCredentials)
    singleOf(::AutoReplyService)
    singleOf(::DeliveryBudget)
    singleOf(::WebhookDeliveryService)
    viewModelOf(::WebhookQueueViewModel)
}

val NAME = "webhooks"

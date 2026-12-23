package me.capcom.smsgateway.modules.webhooks.delivery

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import me.capcom.smsgateway.extensions.configure

object WebhookJson {
    /**
     * Webhook bodies are serialized once, when the event is queued, and those characters are what
     * is stored, signed and sent. HTML escaping is off so that apostrophes and links stay readable.
     */
    val gson: Gson = GsonBuilder().configure().disableHtmlEscaping().create()
}

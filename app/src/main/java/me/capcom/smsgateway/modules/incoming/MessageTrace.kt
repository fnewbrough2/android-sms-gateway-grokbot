package me.capcom.smsgateway.modules.incoming

import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.incoming.db.MessageRoute

/** Who an event was queued for, or why nobody got it. */
data class MessageTrace(val dropReason: DropReason?, val routes: List<MessageRoute>) {
    val isQueued: Boolean
        get() = routes.isNotEmpty()

    companion object {
        fun dropped(reason: DropReason?) = MessageTrace(reason, emptyList())

        fun forwarded(routes: List<MessageRoute>) =
            if (routes.isEmpty()) dropped(DropReason.NoBot) else MessageTrace(null, routes)
    }
}

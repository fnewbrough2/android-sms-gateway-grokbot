package me.capcom.smsgateway.ui.adapters

import android.content.Context
import androidx.annotation.StringRes
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.MessageRoute
import me.capcom.smsgateway.modules.targets.RoutedBy

/** Which bots got the message, or why none did. */
object MessageTraceText {
    /** Null for messages from older versions, and for those that were not meant to be forwarded. */
    fun of(context: Context, message: IncomingMessage): String? {
        message.dropReason?.let {
            return context.getString(R.string.trace_dropped, context.getString(text(it)))
        }
        val routes = message.routes.ifEmpty { return null }
        return context.getString(R.string.trace_forwarded, routes.joinToString { describe(context, it) })
    }

    private fun describe(context: Context, route: MessageRoute): String {
        val name = route.bot ?: return context.getString(R.string.trace_webhook)
        val by = route.by ?: return name
        return context.getString(R.string.trace_bot, name, context.getString(text(by)))
    }

    @StringRes
    private fun text(by: RoutedBy): Int = when (by) {
        RoutedBy.Prefix -> R.string.trace_by_prefix
        RoutedBy.KeywordRule -> R.string.trace_by_keyword
        RoutedBy.SenderRule -> R.string.trace_by_sender
        RoutedBy.ContactRule -> R.string.trace_by_contact
        RoutedBy.GroupRule -> R.string.trace_by_group
        RoutedBy.Allowlist -> R.string.trace_by_allowlist
        RoutedBy.Default -> R.string.trace_by_default
    }

    @StringRes
    private fun text(reason: DropReason): Int = when (reason) {
        DropReason.BlockedSender -> R.string.trace_blocked_sender
        DropReason.ShortCode -> R.string.trace_short_code
        DropReason.OneTimeCode -> R.string.trace_one_time_code
        DropReason.SenderNotAllowed -> R.string.trace_sender_not_allowed
        DropReason.BlockedKeyword -> R.string.trace_blocked_keyword
        DropReason.NoRequiredMatch -> R.string.trace_no_required_match
        DropReason.Duplicate -> R.string.trace_duplicate
        DropReason.BlockedByRule -> R.string.trace_blocked_by_rule
        DropReason.Echo -> R.string.trace_echo
        DropReason.Unmatched -> R.string.trace_unmatched
        DropReason.NoBot -> R.string.trace_no_bot
    }
}

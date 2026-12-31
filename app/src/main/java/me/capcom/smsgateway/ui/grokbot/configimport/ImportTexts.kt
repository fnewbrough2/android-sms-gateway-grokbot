package me.capcom.smsgateway.ui.grokbot.configimport

import android.content.Context
import androidx.annotation.StringRes
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.gbconfig.ImportPlan
import me.capcom.smsgateway.modules.gbconfig.PlannedBot
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookUrls
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent

/** The preview in words. */
class ImportTexts(private val context: Context) {
    /** For example "Importing 3 bots: Atlas, Juno, Hermes (1 new, 2 updated)". */
    fun title(plan: ImportPlan): String {
        val count = plan.bots.size
        if (count == 0) return context.getString(R.string.import_title_filters)

        val kinds = listOfNotNull(
            plan.newBots.takeIf { it > 0 }?.let { context.getString(R.string.import_count_new, it) },
            plan.updatedBots.takeIf { it > 0 }?.let { context.getString(R.string.import_count_updated, it) },
        )
        return context.resources.getQuantityString(
            R.plurals.import_title,
            count,
            count,
            plan.bots.joinToString { it.result.name },
            kinds.joinToString()
        )
    }

    fun kind(bot: PlannedBot): String =
        context.getString(if (bot.isNew) R.string.import_new else R.string.import_updated)

    fun details(bot: PlannedBot): String = listOfNotNull(
        bot.result.prefixes.joinToString().ifEmpty { context.getString(R.string.import_no_prefix) },
        context.getString(
            when (bot.result.authMode) {
                WebhookAuthMode.GROKBOT_HMAC -> R.string.import_auth_hmac
                WebhookAuthMode.BEARER -> R.string.import_auth_bearer
                WebhookAuthMode.LEGACY_SMSGATE -> R.string.import_auth_legacy
            }
        ),
        context.getString(R.string.import_off).takeIf { !bot.result.enabled },
        list(R.string.import_bot_senders, bot.result.senders),
        list(R.string.import_bot_keywords, bot.result.keywords),
        context.getString(R.string.import_bot_replies).takeIf { bot.result.autoReplyEnabled },
        context.getString(R.string.import_bot_recent).takeIf { bot.result.includeRecent },
        events(bot.result.events),
        bot.avatar?.let {
            when {
                it.image != null -> context.getString(R.string.import_bot_picture)
                bot.isNew -> null
                else -> context.getString(R.string.import_bot_no_picture)
            }
        },
        bot.voiceIntro?.let {
            when {
                it.audio != null -> context.getString(R.string.import_bot_voice)
                bot.isNew -> null
                else -> context.getString(R.string.import_bot_no_voice)
            }
        },
    ).joinToString(" · ")

    private fun events(events: List<String>): String {
        if (events.isEmpty()) return context.getString(R.string.import_bot_no_events)
        val labels = events.joinToString { event ->
            EVENT_LABELS[event]?.let(context::getString) ?: event
        }
        return context.getString(R.string.import_bot_events, labels)
    }

    private fun list(@StringRes text: Int, values: List<String>?): String? =
        values?.takeIf { it.isNotEmpty() }?.let { context.getString(text, it.joinToString()) }

    fun url(bot: PlannedBot): String = WebhookUrls.redact(bot.result.url)

    fun key(bot: PlannedBot): String = context.getString(
        when (bot.key) {
            PlannedBot.Key.FromFile -> R.string.import_key_from_file
            PlannedBot.Key.Stored -> R.string.import_key_kept
            PlannedBot.Key.Missing -> R.string.bot_needs_secret
        }
    )

    /** The new address gets the stored key, so the user has to know about it. */
    fun warning(bot: PlannedBot): String? = bot.current?.takeIf { bot.usesStoredKeyElsewhere }?.let {
        context.getString(R.string.import_url_changed, WebhookUrls.redact(it.url))
    }

    fun summary(plan: ImportPlan): String {
        val filters = plan.filters
        return listOfNotNull(
            *plan.warnings.toTypedArray(),
            plan.defaultBot?.let { context.getString(R.string.import_default, it.name) }
                ?: context.getString(R.string.import_no_default),
            filters?.allowedSenders?.let {
                if (it.isEmpty()) context.getString(R.string.import_all_senders)
                else context.getString(R.string.import_allowed_senders, it.joinToString())
            },
            list(R.string.import_blocked_senders, filters?.blockedSenders),
            list(R.string.import_blocked_keywords, filters?.blockedKeywords),
            list(R.string.import_required, filters?.run {
                requiredPrefixes.orEmpty() + requiredKeywords.orEmpty()
            }),
            context.getString(R.string.import_short_codes_dropped).takeIf { filters?.dropShortCodes == true },
            filters?.dropOneTimeCodes?.let {
                context.getString(if (it) R.string.import_otp_dropped else R.string.import_otp_forwarded)
            },
            filters?.dedupWindowSeconds?.let {
                context.resources.getQuantityString(R.plurals.import_dedup, it, it)
            },
            filters?.unmatchedPolicy?.let {
                context.getString(
                    if (it == UnmatchedPolicy.DROP_UNMATCHED) R.string.import_policy_drop
                    else R.string.import_policy_default
                )
            },
            filters?.ignoreSelfEcho?.let {
                context.getString(if (it) R.string.import_echo_on else R.string.import_echo_off)
            },
            filters?.rules?.takeIf { it.isNotEmpty() }?.let {
                context.resources.getQuantityString(R.plurals.import_filter_rules, it.size, it.size)
            },
            plan.routes?.takeIf { it.isNotEmpty() }?.let {
                context.resources.getQuantityString(R.plurals.import_routes, it.size, it.size)
            },
        ).joinToString("\n")
    }

    private companion object {
        val EVENT_LABELS = mapOf(
            WebHookEvent.SmsReceived.value to R.string.event_sms_received,
            WebHookEvent.MmsDownloaded.value to R.string.event_mms_downloaded,
            WebHookEvent.MmsReceived.value to R.string.event_mms_received,
            WebHookEvent.MessageSent.value to R.string.event_message_sent,
            WebHookEvent.MessageDelivered.value to R.string.event_message_delivered,
            WebHookEvent.MessageFailed.value to R.string.event_message_failed,
            WebHookEvent.MessageCancelled.value to R.string.event_message_cancelled,
            WebHookEvent.SmsSent.value to R.string.event_sms_sent,
            WebHookEvent.SmsDelivered.value to R.string.event_sms_delivered,
            WebHookEvent.SmsFailed.value to R.string.event_sms_failed,
            WebHookEvent.SmsCancelled.value to R.string.event_sms_cancelled,
            WebHookEvent.SmsDataReceived.value to R.string.event_data_received,
            WebHookEvent.SystemPing.value to R.string.event_system_ping,
            WebHookEvent.AppStarted.value to R.string.event_app_started,
        )
    }
}

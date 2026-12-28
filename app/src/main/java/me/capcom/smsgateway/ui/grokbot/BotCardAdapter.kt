package me.capcom.smsgateway.ui.grokbot

import android.content.Context
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ItemBotBinding
import me.capcom.smsgateway.databinding.ViewPrefixBadgeBinding
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.db.LastDelivery
import me.capcom.smsgateway.modules.webhooks.db.WebhookStatus
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookUrls
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.ui.showBot

class BotCardAdapter(private val listener: Listener) :
    ListAdapter<BotCard, BotCardAdapter.ViewHolder>(Diff) {

    interface Listener {
        fun onOpen(card: BotCard)
        fun onEnabled(card: BotCard, enabled: Boolean)
        fun onDefault(card: BotCard)
        fun onPing(card: BotCard)
        fun onSetSecret(card: BotCard)
        fun onPreview(card: BotCard)
    }

    /** The bot whose introduction is playing, so its button shows stop. */
    var playingId: String? = null

    class ViewHolder(val binding: ItemBotBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemBotBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.binding.bind(getItem(position), listener, playingId)

    private object Diff : DiffUtil.ItemCallback<BotCard>() {
        override fun areItemsTheSame(oldItem: BotCard, newItem: BotCard) =
            oldItem.bot.id == newItem.bot.id

        override fun areContentsTheSame(oldItem: BotCard, newItem: BotCard) = oldItem == newItem
    }
}

private fun ItemBotBinding.bind(card: BotCard, listener: BotCardAdapter.Listener, playingId: String?) {
    val context = root.context
    val bot = card.bot

    root.setOnClickListener { listener.onOpen(card) }
    imageBot.showBot(card.picture, bot.name, bot.id)
    textName.text = bot.name
    textUrl.text = WebhookUrls.redact(bot.url)

    badges.removeAllViews()
    bot.prefixes.forEach {
        ViewPrefixBadgeBinding.inflate(LayoutInflater.from(context), badges, true).root.text = it
    }
    badges.isVisible = bot.prefixes.isNotEmpty()

    val rules = BotTexts.rules(context, bot)
    textRules.text = rules
    textRules.isVisible = rules != null

    if (card.hasSecret) textSecret.show(R.string.bot_secured, R.color.status_ok)
    else textSecret.show(R.string.bot_needs_secret, R.color.status_error)
    buttonSetSecret.isVisible = !card.hasSecret
    buttonSetSecret.contentDescription = context.getString(R.string.bot_set_secret_for, bot.name)
    buttonSetSecret.setOnClickListener { listener.onSetSecret(card) }

    if (card.isPinging) {
        textDelivery.show(R.string.ping_sending, null)
    } else {
        textDelivery.text = BotTexts.lastDelivery(context, card.lastDelivery)
        textDelivery.setTextColor(
            card.lastDelivery?.takeIf { it.status != WebhookStatus.COMPLETED }
                ?.let { ContextCompat.getColorStateList(context, R.color.status_error) }
                ?: textUrl.textColors
        )
    }

    // The recycled card still has the listener of another bot.
    switchEnabled.setOnCheckedChangeListener(null)
    switchEnabled.isChecked = bot.enabled
    switchEnabled.contentDescription = context.getString(R.string.bot_enabled_for, bot.name)
    switchEnabled.setOnCheckedChangeListener { _, isChecked -> listener.onEnabled(card, isChecked) }

    radioDefault.setOnCheckedChangeListener(null)
    radioDefault.isChecked = bot.isDefault
    radioDefault.contentDescription = context.getString(R.string.bot_default_for, bot.name)
    radioDefault.setOnCheckedChangeListener { _, isChecked ->
        if (isChecked) listener.onDefault(card)
    }

    buttonPing.isEnabled = card.canPing
    buttonPing.contentDescription = context.getString(R.string.bot_ping_for, bot.name)
    buttonPing.setOnClickListener { listener.onPing(card) }

    val isPlaying = playingId == bot.id
    buttonPreview.setIconResource(if (isPlaying) R.drawable.ic_stop else R.drawable.ic_play)
    buttonPreview.contentDescription = context.getString(
        if (isPlaying) R.string.bot_preview_stop_for else R.string.bot_preview_for, bot.name
    )
    buttonPreview.setOnClickListener { listener.onPreview(card) }
}

private fun TextView.show(@StringRes text: Int, @ColorRes color: Int?) {
    setText(text)
    if (color != null) setTextColor(ContextCompat.getColorStateList(context, color))
}

object BotTexts {
    /** What the prefix badges don't show. Null when there is nothing to add. */
    fun rules(context: Context, bot: WebhookTarget): String? = when {
        bot.isDefault && !bot.enabled -> context.getString(R.string.bot_default_off)
        !bot.hasRules && !bot.isDefault -> context.getString(R.string.target_gets_none)
        else -> listOfNotNull(
            bot.keywords.takeIf { it.isNotEmpty() }
                ?.let { context.getString(R.string.bot_keywords, it.joinToString()) },
            bot.senders.takeIf { it.isNotEmpty() }
                ?.let { context.getString(R.string.bot_senders, it.joinToString()) },
        ).joinToString("\n").ifEmpty { null }
    }

    fun lastDelivery(
        context: Context,
        delivery: LastDelivery?,
        now: Long = System.currentTimeMillis(),
    ): String {
        if (delivery == null) return context.getString(R.string.bot_never_sent)

        val kind = context.getString(
            if (delivery.event == WebHookEvent.SystemPing.value) R.string.bot_last_ping
            else R.string.bot_last_message
        )
        val result = when {
            delivery.httpCode != null -> context.getString(
                R.string.bot_last_http, delivery.httpCode, delivery.latencyMs ?: 0
            )

            else -> delivery.error ?: context.getString(R.string.ping_result_not_sent)
        }
        val time = when {
            now - delivery.attemptedAt < DateUtils.MINUTE_IN_MILLIS -> context.getString(R.string.just_now)
            else -> DateUtils.getRelativeTimeSpanString(
                delivery.attemptedAt, now, DateUtils.MINUTE_IN_MILLIS
            )
        }
        val retry = context.getString(R.string.bot_last_retry)
            .takeIf { delivery.status == WebhookStatus.FAILED }

        return listOfNotNull("$kind: $result", time, retry).joinToString(" · ")
    }
}

fun DeliveryResult.summary(context: Context): String = when {
    httpCode != null -> context.getString(R.string.ping_result_http, httpCode, latencyMs)
    latencyMs > 0 -> context.getString(R.string.ping_result_no_response, latencyMs)
    else -> context.getString(R.string.ping_result_not_sent)
}

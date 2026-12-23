package me.capcom.smsgateway.ui.grokbot

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ItemWebhookFilterBinding
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule

class WebhookFilterAdapter(
    private val listener: Listener,
) : RecyclerView.Adapter<WebhookFilterAdapter.Holder>() {
    interface Listener {
        fun onEdit(rule: WebhookFilterRule)
        fun onEnabled(rule: WebhookFilterRule, enabled: Boolean)
        fun onDelete(rule: WebhookFilterRule)
    }

    private var rules: List<WebhookFilterRule> = emptyList()

    fun submit(rules: List<WebhookFilterRule>) {
        this.rules = rules
        notifyDataSetChanged()
    }

    override fun getItemCount() = rules.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemWebhookFilterBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rules[position])

    inner class Holder(private val binding: ItemWebhookFilterBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(rule: WebhookFilterRule) = with(binding) {
            val context = root.context
            textTitle.text = rule.label?.takeIf { it.isNotBlank() } ?: rule.value
            val action = context.getString(
                if (rule.action == WebhookFilterRule.ACTION_ALLOW) R.string.filters_webhook_allow
                else R.string.filters_webhook_block
            )
            val match = context.getString(
                when (rule.match) {
                    WebhookFilterRule.MATCH_KEYWORD -> R.string.filters_webhook_keyword
                    WebhookFilterRule.MATCH_PREFIX -> R.string.filters_webhook_prefix
                    else -> R.string.filters_webhook_sender
                }
            )
            textDetail.text = listOfNotNull(
                action,
                match,
                rule.value.takeIf { rule.label != null },
            ).joinToString(" · ")

            root.setOnClickListener { listener.onEdit(rule) }
            switchEnabled.setOnCheckedChangeListener(null)
            switchEnabled.isChecked = rule.enabled
            switchEnabled.contentDescription = context.getString(R.string.routes_enabled_for, textTitle.text)
            switchEnabled.setOnCheckedChangeListener { _, checked ->
                if (checked != rule.enabled) listener.onEnabled(rule, checked)
            }
            buttonDelete.setOnClickListener { listener.onDelete(rule) }
        }
    }
}

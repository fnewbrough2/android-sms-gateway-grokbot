package me.capcom.smsgateway.ui.grokbot

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ItemRoutingRuleBinding
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

class RoutingRuleAdapter(
    private val listener: Listener,
) : RecyclerView.Adapter<RoutingRuleAdapter.Holder>() {
    interface Listener {
        fun onEdit(rule: RoutingRule)
        fun onEnabled(rule: RoutingRule, enabled: Boolean)
        fun onDelete(rule: RoutingRule)
    }

    private var rules: List<RoutingRule> = emptyList()
    private var bots: Map<String, WebhookTarget> = emptyMap()

    fun submit(rules: List<RoutingRule>, bots: List<WebhookTarget>) {
        this.rules = rules
        this.bots = bots.associateBy { it.id }
        notifyDataSetChanged()
    }

    override fun getItemCount() = rules.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemRoutingRuleBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rules[position])

    inner class Holder(private val binding: ItemRoutingRuleBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(rule: RoutingRule) = with(binding) {
            val context = root.context
            val bot = bots[rule.targetBotId]
            textTitle.text = rule.label?.takeIf { it.isNotBlank() }
                ?: rule.phone
                ?: rule.conversationTitle
                ?: rule.conversationKey
                ?: context.getString(R.string.routes_untitled)
            val kind = context.getString(
                if (rule.kind == RoutingRule.KIND_GROUP) R.string.routes_kind_group
                else R.string.routes_kind_contact
            )
            val botName = bot?.name ?: context.getString(R.string.routes_bot_missing)
            textDetail.text = listOfNotNull(
                kind,
                botName,
                rule.phone?.takeIf { rule.label != null },
                rule.conversationTitle?.takeIf { rule.label != null },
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

package me.capcom.smsgateway.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ItemIncomingMessageBinding
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.incoming.vm.BotFace
import me.capcom.smsgateway.ui.showBot
import java.text.DateFormat
import java.util.Date

class IncomingMessagesAdapter :
    ListAdapter<IncomingMessage, IncomingMessagesAdapter.IncomingMessageViewHolder>(DiffCallback()) {
    /** By name. */
    var bots: Map<String, BotFace> = emptyMap()
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): IncomingMessageViewHolder {
        return IncomingMessageViewHolder(
            ItemIncomingMessageBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )
    }

    override fun onBindViewHolder(holder: IncomingMessageViewHolder, position: Int) {
        holder.bind(getItem(position), bots)
    }

    class IncomingMessageViewHolder(
        private val binding: ItemIncomingMessageBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: IncomingMessage, bots: Map<String, BotFace>) {
            binding.textViewSender.text = item.sender
            binding.textViewType.text = when (item.type) {
                IncomingMessageType.SMS -> binding.root.context.getString(R.string.incoming_type_sms)
                IncomingMessageType.DATA_SMS -> binding.root.context.getString(R.string.incoming_type_data_sms)
                IncomingMessageType.RCS -> binding.root.context.getString(R.string.incoming_type_rcs)
                IncomingMessageType.MMS,
                IncomingMessageType.MMS_DOWNLOADED -> binding.root.context.getString(R.string.incoming_type_mms)
            }
            binding.textViewDate.text =
                DateFormat.getDateTimeInstance().format(Date(item.createdAt))
            binding.textViewPreview.text = item.contentPreview
            val trace = MessageTraceText.of(binding.root.context, item)
            binding.textViewTrace.text = trace
            binding.textViewTrace.isVisible = trace != null

            val bot = item.routes.firstNotNullOfOrNull { it.bot }.takeIf { item.dropReason == null }
            binding.imageBot.isVisible = bot != null
            if (bot != null) {
                val face = bots[bot]
                binding.imageBot.showBot(face?.picture, bot, seed = face?.id ?: bot)
            }
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<IncomingMessage>() {
        override fun areItemsTheSame(oldItem: IncomingMessage, newItem: IncomingMessage): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(
            oldItem: IncomingMessage,
            newItem: IncomingMessage
        ): Boolean {
            return oldItem == newItem
        }
    }
}

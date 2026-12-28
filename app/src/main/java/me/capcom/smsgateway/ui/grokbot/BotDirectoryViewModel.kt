package me.capcom.smsgateway.ui.grokbot

import android.graphics.Bitmap
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.db.LastDelivery
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult

data class BotCard(
    val bot: WebhookTarget,
    val hasSecret: Boolean,
    val lastDelivery: LastDelivery?,
    val isPinging: Boolean,
    /** Null when the bot has none. */
    val picture: Bitmap?,
    /** True when a spoken introduction is stored, so a tap can play it. */
    val hasVoiceIntro: Boolean = false,
) {
    val canPing: Boolean
        get() = hasSecret && bot.enabled && !isPinging
}

class PingOutcome(val bot: WebhookTarget, val result: DeliveryResult)

private data class DirectoryRows(
    val bots: List<WebhookTarget>,
    val lastDeliveries: List<LastDelivery>,
    val pinging: Set<String>,
    val pictures: Map<String, Bitmap>,
)

class BotDirectoryViewModel(
    private val targets: WebhookTargetsService,
    deliveries: WebhookQueueRepository,
    avatars: BotAvatars,
    voiceIntros: BotVoiceIntros,
) : ViewModel() {
    private val pinging = MutableStateFlow(emptySet<String>())
    private val outcomes = Channel<PingOutcome>(Channel.UNLIMITED)

    val bots: LiveData<List<BotCard>> = combine(
        combine(
            targets.observe(),
            deliveries.observeLastDeliveries(),
            targets.observeSecrets(),
            pinging,
            avatars.observe(),
        ) { bots, lastDeliveries, _, pinging, pictures ->
            DirectoryRows(bots, lastDeliveries, pinging, pictures)
        },
        voiceIntros.observeIds(),
    ) { rows, voices ->
        val byBot = rows.lastDeliveries.associateBy { it.targetId }
        rows.bots.map {
            BotCard(
                it, targets.hasSecret(it.id), byBot[it.id], it.id in rows.pinging,
                rows.pictures[it.id], it.id in voices,
            )
        }
    }.flowOn(Dispatchers.IO).asLiveData()

    val pingOutcomes: Flow<PingOutcome> = outcomes.receiveAsFlow()

    fun ping(bot: WebhookTarget) {
        if (bot.id in pinging.value) return
        pinging.update { it + bot.id }
        viewModelScope.launch {
            try {
                outcomes.send(PingOutcome(bot, targets.sendTestPing(bot)))
            } finally {
                pinging.update { it - bot.id }
            }
        }
    }

    fun setEnabled(bot: WebhookTarget, enabled: Boolean) = targets.setEnabled(bot.id, enabled)

    fun setDefault(bot: WebhookTarget) = targets.setDefault(bot.id)
}

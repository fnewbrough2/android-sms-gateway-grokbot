package me.capcom.smsgateway.modules.incoming.vm

import android.graphics.Bitmap
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.map
import androidx.lifecycle.switchMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageTotals
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.incoming.repositories.IncomingMessagesRepository
import me.capcom.smsgateway.modules.targets.WebhookTargetsService

/** @property picture null when the bot has none */
data class BotFace(val id: String, val picture: Bitmap?)

class IncomingMessagesListViewModel(
    private val repository: IncomingMessagesRepository,
    targets: WebhookTargetsService,
    avatars: BotAvatars,
) : ViewModel() {
    val totals: LiveData<IncomingMessageTotals> = repository.totals

    /** By name, because that is all a message remembers. Names that two bots share are left out. */
    val bots: LiveData<Map<String, BotFace>> =
        combine(targets.observe(), avatars.observe()) { bots, pictures ->
            bots.groupBy { it.name }.values.mapNotNull { it.singleOrNull() }
                .associate { it.name to BotFace(it.id, pictures[it.id]) }
        }.distinctUntilChanged().flowOn(Dispatchers.IO).asLiveData()

    private val _queryParams = MutableLiveData<Pair<Int, IncomingMessageType?>>(chunkSize to null)
    val filter: LiveData<IncomingMessageType?> = _queryParams.map { it.second }

    private val _messages = MediatorLiveData<List<IncomingMessage>>()
    val messages: LiveData<List<IncomingMessage>> = _messages

    private var isLoading = false
    private var hasMore = true

    init {
        _messages.addSource(_queryParams.switchMap { (l, type) ->
            repository.selectLast(l, type)
        }) {
            _messages.value = it
            hasMore = it.size >= (_queryParams.value?.first ?: chunkSize)
            isLoading = false
        }
    }

    fun loadMore(index: Int = 0) {
        val currentLimit = _queryParams.value?.first ?: 0
        if (currentLimit >= index + chunkSize || isLoading || !hasMore) return

        isLoading = true
        _queryParams.value = (currentLimit + chunkSize) to _queryParams.value?.second
    }

    fun setFilter(type: IncomingMessageType?) {
        val current = _queryParams.value
        if (current?.second == type) return

        _queryParams.value = chunkSize to type
        hasMore = true
    }

    companion object {
        private const val chunkSize = 50
    }
}

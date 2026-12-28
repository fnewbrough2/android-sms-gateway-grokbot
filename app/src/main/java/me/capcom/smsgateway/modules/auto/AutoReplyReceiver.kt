package me.capcom.smsgateway.modules.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Receives the Reply and Mark-as-read actions from an Android Auto voice card.
 * Not exported: only this app's explicit PendingIntents can start it.
 */
class AutoReplyReceiver : BroadcastReceiver(), KoinComponent {
    private val chat: AutoVoiceChat by inject()

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            ACTION_MARK_AS_READ -> intent.getStringExtra(EXTRA_BOT_ID)?.let(chat::markRead)
            ACTION_REPLY -> {
                val transcript = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(AutoVoiceNotifications.KEY_TEXT_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                val botId = intent.getStringExtra(EXTRA_BOT_ID) ?: return
                val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID) ?: return
                if (transcript.isEmpty()) return
                // The card has to show the words now, or Android Auto keeps its spinner.
                val generation = chat.appendUser(botId, conversationId, transcript) ?: return
                val pending = goAsync()
                scope.launch {
                    try {
                        chat.deliver(botId, conversationId, transcript, generation)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "me.capcom.smsgateway.action.AUTO_VOICE_REPLY"
        const val ACTION_MARK_AS_READ = "me.capcom.smsgateway.action.AUTO_VOICE_READ"
        const val EXTRA_BOT_ID = "botId"
        const val EXTRA_CONVERSATION_ID = "conversationId"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

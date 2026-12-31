package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/** What an import is going to do, for the user to check first. */
class ImportPlan(
    val bots: List<PlannedBot>,
    val filters: ConfigFilters?,
    /** Gets the messages without a prefix afterwards. Null when nobody does. */
    val defaultBot: WebhookTarget?,
    /** Null when the file has no `routes` field, so the rules on the phone stay as they are. */
    val routes: List<RoutingRule>? = null,
    /** Null when the file has no `replyRelay`, so the relay on the phone stays as it is. */
    val replyRelay: ConfigReplyRelay? = null,
    /** Notes that do not stop the import. */
    val warnings: List<String> = emptyList(),
) {
    val newBots: Int
        get() = bots.count { it.isNew }

    val updatedBots: Int
        get() = bots.count { !it.isNew }

    fun wipe() {
        bots.forEach { it.secret?.wipe() }
        replyRelay?.secret?.wipe()
    }
}

class PlannedBot(
    val current: WebhookTarget?,
    val result: WebhookTarget,
    val secret: ConfigSecret?,
    hasStoredSecret: Boolean,
    /** Null keeps the picture on the phone. */
    val avatar: ConfigAvatar? = null,
    /** Null keeps the spoken introduction on the phone. */
    val voiceIntro: ConfigVoiceIntro? = null,
) {
    enum class Key { FromFile, Stored, Missing }

    val isNew: Boolean = current == null

    val key: Key = when {
        secret != null -> Key.FromFile
        hasStoredSecret -> Key.Stored
        else -> Key.Missing
    }

    /** Whoever wrote the file decides where a key goes that is not in the file. */
    val usesStoredKeyElsewhere: Boolean =
        key == Key.Stored && current != null && current.url != result.url
}

package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/** What an import is going to do, for the user to check first. */
class ImportPlan(
    val bots: List<PlannedBot>,
    val filters: ConfigFilters?,
    /** Gets the messages without a prefix afterwards. Null when nobody does. */
    val defaultBot: WebhookTarget?,
) {
    val newBots: Int
        get() = bots.count { it.isNew }

    val updatedBots: Int
        get() = bots.count { !it.isNew }

    fun wipe() = bots.forEach { it.secret?.wipe() }
}

class PlannedBot(
    val current: WebhookTarget?,
    val result: WebhookTarget,
    val secret: ConfigSecret?,
    hasStoredSecret: Boolean,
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

package me.capcom.smsgateway.modules.gbconfig

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/**
 * Merges a config into the bots on this phone. Bots that the config doesn't have stay as they are,
 * and so do the rules and keys that it doesn't mention.
 */
class ConfigImporter(
    private val targets: WebhookTargetsService,
    private val filters: FilterSettings,
) {
    fun plan(config: GbConfig): ImportPlan {
        val saved = targets.getAll()
        val matches = match(config.bots, saved)
        val newDefault = config.bots.find { it.isDefault == true }
        val firstNew = targets.newTarget()

        val planned = config.bots.mapIndexed { index, bot ->
            val current = matches[bot]
            val base = current ?: firstNew.copy(
                id = bot.id?.takeIf { id -> saved.none { it.id == id } } ?: NanoIdUtils.randomNanoId(),
                name = bot.id ?: bot.prefix?.value.orEmpty(),
                isDefault = false,
                // Keeps the order of the file, the list is sorted by time.
                createdAt = firstNew.createdAt + index,
            )
            val result = base.copy(
                configId = bot.id ?: base.configId,
                name = bot.name ?: base.name,
                url = bot.url,
                prefixes = mergePrefix(base.prefixes, bot.prefix),
                authMode = bot.authMode ?: base.authMode,
                enabled = bot.enabled ?: base.enabled,
                isDefault = if (newDefault != null) bot === newDefault else bot.isDefault ?: base.isDefault,
            )
            PlannedBot(current, result, bot.secret, current != null && targets.hasSecret(current.id))
        }

        val changed = planned.map { it.result }
        val defaultBot = changed.find { it.isDefault }
            ?: saved.find { target -> target.isDefault && changed.none { it.id == target.id } }

        return ImportPlan(planned, config.filters, defaultBot?.takeIf { it.enabled })
    }

    /** Applies everything or nothing, and wipes the secrets of the plan. */
    fun apply(plan: ImportPlan) = try {
        targets.saveImported(
            plan.bots.map { it.result },
            plan.bots.mapNotNull { bot -> bot.secret?.let { bot.result.id to it.toByteArray() } }.toMap()
        )
        plan.filters?.let(::applyFilters)
    } finally {
        plan.wipe()
    }

    private fun applyFilters(config: ConfigFilters) {
        val rules = filters.rules
        filters.rules = rules.copy(
            allowedSenders = config.allowedSenders ?: rules.allowedSenders,
            dropOneTimeCodes = config.dropOneTimeCodes ?: rules.dropOneTimeCodes,
        )
        config.dedupWindowSeconds?.let { filters.dedupWindowSeconds = it }
    }

    /** Ids win over prefixes for the whole file, so that two bots can swap their prefixes. */
    private fun match(bots: List<ConfigBot>, saved: List<WebhookTarget>): Map<ConfigBot, WebhookTarget> {
        val free = saved.toMutableList()
        val matches = mutableMapOf<ConfigBot, WebhookTarget>()

        fun pass(isSame: (ConfigBot, WebhookTarget) -> Boolean) = bots
            .filter { it !in matches }
            .forEach { bot ->
                free.find { isSame(bot, it) }?.let {
                    free -= it
                    matches[bot] = it
                }
            }

        pass { bot, target -> bot.id != null && target.configId == bot.id }
        pass { bot, target -> bot.id != null && target.id == bot.id }
        pass { bot, target ->
            val prefix = bot.prefix?.value?.let(ConfigPrefix::normalize)
            prefix != null && target.prefixes.any { ConfigPrefix.normalize(it) == prefix }
        }
        // The bot from the setup screen has no prefix. Without this it would be added again.
        pass { bot, target ->
            bot.prefix?.value == null && target.prefixes.isEmpty() && target.url == bot.url
        }
        return matches
    }

    private fun mergePrefix(current: List<String>, prefix: ConfigPrefix?): List<String> {
        if (prefix == null) return current
        val value = prefix.value ?: return emptyList()
        val normalized = ConfigPrefix.normalize(value)
        // Prefixes that were added on the phone stay when the one in the file is among them.
        return if (current.any { ConfigPrefix.normalize(it) == normalized }) {
            current.map { if (ConfigPrefix.normalize(it) == normalized) value else it }.distinct()
        } else {
            listOf(value)
        }
    }
}

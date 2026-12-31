package me.capcom.smsgateway.modules.gbconfig

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.avatars.AvatarImages
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.WebhookFilterIdentity
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.GroupNames
import me.capcom.smsgateway.modules.routing.PhoneNumbers
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.auto.AutoVoiceSettings
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/**
 * Merges a config into the bots on this phone. Bots that the config doesn't have stay as they are,
 * and so do the rules and keys that it doesn't mention.
 */
class ConfigImporter(
    private val targets: WebhookTargetsService,
    private val filters: FilterSettings,
    private val routing: RoutingRulesService,
    private val webhookFilters: WebhookFilterRulesService,
    private val voice: AutoVoiceSettings,
) {
    /** @throws GbConfigException when a picture is damaged */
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
                prefixes = mergePrefixes(base.prefixes, bot),
                authMode = bot.authMode ?: base.authMode,
                enabled = bot.enabled ?: base.enabled,
                isDefault = if (newDefault != null) bot === newDefault else bot.isDefault ?: base.isDefault,
                autoReplyEnabled = bot.autoReplyEnabled ?: base.autoReplyEnabled,
                maxDeliveriesPerHour = bot.maxDeliveriesPerHour ?: base.maxDeliveriesPerHour,
                coalesceWindowSeconds = bot.coalesceWindowSeconds ?: base.coalesceWindowSeconds,
                includeRecent = bot.includeRecent ?: base.includeRecent,
                maxBodyBytes = bot.maxBodyBytes ?: base.maxBodyBytes,
                senders = bot.senders ?: base.senders,
                keywords = bot.keywords ?: base.keywords,
                events = bot.events ?: base.events,
            )
            PlannedBot(
                current, result, bot.secret, current != null && targets.hasSecret(current.id),
                bot.avatar?.let { picture(it, "bots[$index].avatar") },
                bot.voiceIntro,
            )
        }

        val changed = planned.map { it.result }
        val defaultBot = changed.find { it.isDefault }
            ?: saved.find { target -> target.isDefault && changed.none { it.id == target.id } }

        return ImportPlan(
            planned,
            config.filters,
            defaultBot?.takeIf { it.enabled },
            config.routes?.let { mergeRoutes(it, planned, saved) },
            config.replyRelay,
            config.warnings,
        )
    }

    /** Applies everything or nothing, and wipes the secrets of the plan. */
    fun apply(plan: ImportPlan) = try {
        targets.saveImported(
            plan.bots.map { it.result },
            plan.bots.mapNotNull { bot -> bot.secret?.let { bot.result.id to it.toByteArray() } }.toMap(),
            plan.bots.mapNotNull { bot -> bot.avatar?.let { bot.result.id to it.image } }.toMap(),
            plan.bots.mapNotNull { bot ->
                bot.voiceIntro?.let { intro ->
                    bot.result.id to intro.audio?.let { audio -> audio to intro.mimeType!! }
                }
            }.toMap(),
        )
        plan.filters?.let(::applyFilters)
        plan.routes?.let(routing::saveImported)
        plan.replyRelay?.let(voice::applyImported)
    } finally {
        plan.wipe()
    }

    /** The file can come from anywhere, so its pictures are treated like photos. */
    private fun picture(avatar: ConfigAvatar, path: String): ConfigAvatar {
        val image = avatar.image ?: return avatar
        return ConfigAvatar(AvatarImages.normalize(image) ?: throw GbConfigException("$path is damaged"))
    }

    /**
     * A route updates the contact or group that is already on the phone. Routes the file does not
     * mention are left out of the result, and [RoutingRulesService.saveImported] does not delete them.
     */
    private fun mergeRoutes(
        routes: List<ConfigRoute>,
        planned: List<PlannedBot>,
        saved: List<WebhookTarget>,
    ): List<RoutingRule> {
        val existing = routing.getAll()
        val now = System.currentTimeMillis()
        return routes.map { route ->
            val targetId = planned.find { it.result.configId == route.botId }?.result?.id
                ?: saved.find { it.configId == route.botId || it.id == route.botId }?.id
                ?: throw GbConfigException("A route names a bot that is not in this config")
            val current = existing.find { sameRoute(it, route) }
            RoutingRule(
                id = current?.id ?: NanoIdUtils.randomNanoId(),
                kind = route.kind,
                enabled = route.enabled ?: current?.enabled ?: true,
                label = route.label ?: current?.label,
                phone = route.phone ?: current?.phone,
                conversationTitle = route.title ?: current?.conversationTitle,
                conversationKey = route.conversationKey ?: current?.conversationKey,
                targetBotId = targetId,
                createdAt = current?.createdAt ?: now,
                updatedAt = now,
            )
        }
    }

    private fun sameRoute(saved: RoutingRule, route: ConfigRoute): Boolean {
        if (saved.kind != route.kind) return false
        return when (route.kind) {
            RoutingRule.KIND_CONTACT -> PhoneNumbers.matches(saved.phone.orEmpty(), route.phone)
            RoutingRule.KIND_GROUP ->
                GroupNames.key(saved.conversationTitle) == GroupNames.key(route.title) &&
                        saved.conversationKey?.trim().orEmpty() == route.conversationKey?.trim().orEmpty()

            else -> false
        }
    }

    private fun applyFilters(config: ConfigFilters) {
        val rules = filters.rules
        filters.rules = rules.copy(
            allowedSenders = config.allowedSenders ?: rules.allowedSenders,
            dropOneTimeCodes = config.dropOneTimeCodes ?: rules.dropOneTimeCodes,
            blockedSenders = config.blockedSenders ?: rules.blockedSenders,
            blockedKeywords = config.blockedKeywords ?: rules.blockedKeywords,
            requiredPrefixes = config.requiredPrefixes ?: rules.requiredPrefixes,
            requiredKeywords = config.requiredKeywords ?: rules.requiredKeywords,
            dropShortCodes = config.dropShortCodes ?: rules.dropShortCodes,
        )
        config.dedupWindowSeconds?.let { filters.dedupWindowSeconds = it }
        config.unmatchedPolicy?.let { filters.unmatchedPolicy = it }
        config.ignoreSelfEcho?.let { filters.ignoreSelfEcho = it }
        config.rules?.let { webhookFilters.saveImported(mergeFilterRules(it)) }
    }

    /**
     * A rule updates the block or allow entry that is already on the phone. Rules the file does
     * not mention are left out of the result, and [WebhookFilterRulesService.saveImported] does
     * not delete them.
     */
    private fun mergeFilterRules(rules: List<ConfigFilterRule>): List<WebhookFilterRule> {
        val existing = webhookFilters.getAll()
        val now = System.currentTimeMillis()
        return rules.map { rule ->
            val current = existing.find {
                WebhookFilterIdentity.key(it.action, it.match, it.value) ==
                    WebhookFilterIdentity.key(rule.action, rule.match, rule.value)
            }
            WebhookFilterRule(
                id = current?.id ?: NanoIdUtils.randomNanoId(),
                enabled = rule.enabled ?: current?.enabled ?: true,
                action = rule.action,
                match = rule.match,
                value = rule.value,
                label = rule.label ?: current?.label,
                createdAt = current?.createdAt ?: now,
                updatedAt = now,
            )
        }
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

    private fun mergePrefixes(current: List<String>, bot: ConfigBot): List<String> {
        val prefix = bot.prefix
        if (bot.morePrefixes != null) {
            val first = if (prefix != null) prefix.value else current.firstOrNull()
            return (listOfNotNull(first) + bot.morePrefixes).distinct()
        }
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

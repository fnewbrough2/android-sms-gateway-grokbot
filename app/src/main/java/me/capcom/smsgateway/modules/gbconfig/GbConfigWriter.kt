package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import me.capcom.smsgateway.modules.auto.AutoVoiceSettings
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

/** Writes the bots with their pictures, introductions, routes and filters of this phone as a version 1 config, for [GbConfigReader]. */
class GbConfigWriter(
    private val targets: WebhookTargetsService,
    private val filters: FilterSettings,
    private val routing: RoutingRulesService,
    private val webhookFilters: WebhookFilterRulesService,
    private val secrets: SecretStore,
    private val avatars: BotAvatars,
    private val voiceIntros: BotVoiceIntros,
    private val voice: AutoVoiceSettings,
) {
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /** @return JSON that everyone can read, with every `secret` empty */
    fun writePlain(): ByteArray = write(withSecrets = false)

    /**
     * The same with the keys, encrypted.
     *
     * @param passphrase the caller has to wipe it
     */
    fun writeEncrypted(passphrase: CharArray): ByteArray {
        val plain = write(withSecrets = true)
        try {
            val file = gson.toJson(GbConfigEnvelope.encrypt(plain, passphrase).toJson()).toByteArray()
            if (file.size > GbConfigReader.MAX_BYTES) throw GbConfigException(TOO_LARGE)
            return file
        } finally {
            plain.fill(0)
        }
    }

    private fun write(withSecrets: Boolean): ByteArray {
        val bots = targets.getAll()
        val ids = configIds(bots)
        val root = JsonObject().apply {
            addProperty("version", GbConfigReader.VERSION)
            add("bots", bots(bots, ids, withSecrets))
            add("filters", filters())
            add("routes", routes(ids))
            replyRelay(withSecrets)?.let { add("replyRelay", it) }
        }
        val bytes = gson.toJson(root).toByteArray()
        try {
            if (bytes.size > GbConfigReader.MAX_BYTES) throw GbConfigException(TOO_LARGE)
            // A file that no phone can import would only be noticed when it is needed.
            GbConfigReader.readPlain(bytes).wipe()
        } catch (e: GbConfigException) {
            bytes.fill(0)
            throw e
        }
        return bytes
    }

    /** The id from the last import, so that the file updates the same bots where it came from. */
    private fun configIds(bots: List<WebhookTarget>): Map<String, String> {
        val ids = mutableMapOf<String, String>()
        bots.sortedByDescending { it.configId != null }.forEach { bot ->
            ids[bot.id] = generateSequence(1) { it + 1 }
                .flatMap { n -> listOfNotNull(bot.configId, bot.id).map { if (n == 1) it else "$it-$n" } }
                .first { it !in ids.values }
        }
        return ids
    }

    private fun bots(bots: List<WebhookTarget>, ids: Map<String, String>, withSecrets: Boolean): JsonArray {
        val used = mutableSetOf<String>()
        return bots.toJson { bot ->
            // Several bots can share a prefix on the phone, but `prefix` names one bot in the file.
            val prefix = bot.prefixes.find {
                val normalized = ConfigPrefix.normalize(it)
                normalized.isNotEmpty() && used.add(normalized)
            }
            JsonObject().apply {
                addProperty("id", ids.getValue(bot.id))
                addProperty("name", clean(bot.name))
                addProperty("prefix", prefix?.let(::clean).orEmpty())
                add("morePrefixes", texts(bot.prefixes - setOfNotNull(prefix)))
                addProperty("webhookUrl", bot.url)
                addProperty(
                    "authMode", when (bot.authMode) {
                        WebhookAuthMode.GROKBOT_HMAC -> "hmac-sha256"
                        WebhookAuthMode.BEARER -> "bearer"
                        WebhookAuthMode.LEGACY_SMSGATE -> "legacy-smsgate"
                    }
                )
                addProperty("enabled", bot.enabled)
                addProperty("isDefault", bot.isDefault)
                addProperty(
                    "secret",
                    if (withSecrets) secrets.get(SecretStore.target(bot.id)).orEmpty() else ""
                )
                add("senders", texts(bot.senders))
                add("keywords", texts(bot.keywords))
                add("events", texts(bot.events.filter { event ->
                    WebhookTargetsService.EVENTS.any { it.value == event }
                }))
                addProperty("maxBodyBytes", bot.maxBodyBytes)
                addProperty("autoReplyEnabled", bot.autoReplyEnabled)
                addProperty("maxDeliveriesPerHour", bot.maxDeliveriesPerHour)
                addProperty("coalesceWindowSeconds", bot.coalesceWindowSeconds)
                addProperty("includeRecent", bot.includeRecent)
                avatars.getImage(bot.id)?.let { addProperty("avatar", ConfigAvatar(it).toDataUri()) }
                voiceIntros.get(bot.id)?.let {
                    addProperty("voiceIntro", ConfigVoiceIntro(it.audio, it.mimeType).toDataUri())
                }
            }
        }
    }

    /** Plain exports leave the key out. It lives in the Keystore, not in a file anyone can read. */
    private fun replyRelay(withSecrets: Boolean): JsonObject? {
        val url = voice.replyRelayUrl ?: return null
        return JsonObject().apply {
            addProperty("url", url)
            if (withSecrets) voice.replyRelaySecret()?.let { addProperty("secret", it) }
        }
    }

    private fun filters() = JsonObject().apply {
        val rules = filters.rules
        add("allowedSenders", texts(rules.allowedSenders))
        add("blockedSenders", texts(rules.blockedSenders))
        add("blockedKeywords", texts(rules.blockedKeywords))
        add("requiredPrefixes", texts(rules.requiredPrefixes))
        add("requiredKeywords", texts(rules.requiredKeywords))
        addProperty("dropShortCodes", rules.dropShortCodes)
        addProperty("dropOtp", rules.dropOneTimeCodes)
        addProperty("dedupWindowSeconds", filters.dedupWindowSeconds)
        addProperty("unmatchedPolicy", filters.unmatchedPolicy.wire)
        addProperty("ignoreSelfEcho", filters.ignoreSelfEcho)
        add("rules", webhookFilters.getAll().toJson { rule ->
            JsonObject().apply {
                addProperty("action", rule.action)
                addProperty("match", rule.match)
                addProperty("value", clean(rule.value))
                rule.label?.let { addProperty("label", clean(it)) }
                addProperty("enabled", rule.enabled)
            }
        })
    }

    private fun routes(ids: Map<String, String>) = routing.getAll()
        .filter { it.targetBotId in ids }
        .toJson { rule ->
            JsonObject().apply {
                val isContact = rule.kind == RoutingRule.KIND_CONTACT
                addProperty("type", if (isContact) "contact" else "group")
                addProperty("bot", ids.getValue(rule.targetBotId))
                if (isContact) {
                    addProperty("phone", rule.phone)
                } else {
                    rule.conversationTitle?.let { addProperty("title", clean(it)) }
                    rule.conversationKey?.let { addProperty("conversationKey", clean(it)) }
                }
                rule.label?.let { addProperty("label", clean(it)) }
                addProperty("enabled", rule.enabled)
            }
        }

    private fun <T> List<T>.toJson(convert: (T) -> JsonObject) =
        JsonArray().also { array -> forEach { array.add(convert(it)) } }

    private fun texts(values: List<String>) = JsonArray().also { array -> values.forEach { array.add(clean(it)) } }

    /** The reader refuses line breaks. */
    private fun clean(text: String) =
        text.map { if (it.isISOControl()) ' ' else it }.joinToString("")

    private companion object {
        const val TOO_LARGE = "There are too many bots, pictures, introductions, routes or filters for one config"
    }
}

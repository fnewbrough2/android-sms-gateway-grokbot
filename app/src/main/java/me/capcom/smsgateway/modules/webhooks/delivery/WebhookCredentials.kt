package me.capcom.smsgateway.modules.webhooks.delivery

import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.targets.db.WebhookTargetsDao
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.db.WebHook
import me.capcom.smsgateway.modules.webhooks.db.WebHooksDao

/** What a delivery is addressed to. Events are queued against ids, so later edits apply to them. */
data class WebhookDestination(
    val targetId: String?,
    val webhookId: String?,
    val name: String?,
    val url: String,
)

sealed class ResolvedDestination {
    data class Ready(
        val url: String,
        val mode: WebhookAuthMode,
        val secret: String,
        /** The user lets this bot answer into the conversation. */
        val acceptsReply: Boolean = false,
    ) : ResolvedDestination()

    /** @param retryable false when the destination is gone and only the user can bring it back. */
    data class Unavailable(val reason: String, val retryable: Boolean) : ResolvedDestination()
}

/** Looks up the current URL, auth mode and secret right before a request is sent. */
class WebhookCredentials(
    private val targets: WebhookTargetsDao,
    private val webhooks: WebHooksDao,
    private val secrets: SecretStore,
    private val settings: WebhooksSettings,
) {
    fun resolve(destination: WebhookDestination): ResolvedDestination = when {
        destination.targetId != null ->
            targets.get(destination.targetId)?.let(::forTarget)
                ?: ResolvedDestination.Unavailable("The bot target was deleted", false)

        destination.webhookId != null ->
            webhooks.get(destination.webhookId)?.let(::forWebhook)
                ?: ResolvedDestination.Unavailable("The webhook was deleted", false)

        // Rows queued before the upgrade only have a URL.
        else -> withDefaultSecret(destination.url, settings.authMode)
    }

    /** The bot of a delivery. Null for a registered webhook, and for a bot that gets nothing. */
    fun activeTarget(id: String?): WebhookTarget? = id?.let(targets::get)?.takeIf { it.enabled }

    private fun forTarget(target: WebhookTarget): ResolvedDestination {
        if (!target.enabled) {
            return ResolvedDestination.Unavailable("The bot target is turned off", false)
        }
        val secret = secrets.get(SecretStore.target(target.id))
            ?: return ResolvedDestination.Unavailable(NO_SECRET, true)
        return ResolvedDestination.Ready(target.url, target.authMode, secret, target.autoReplyEnabled)
    }

    private fun forWebhook(webhook: WebHook): ResolvedDestination {
        val mode = webhook.authMode ?: settings.authMode
        secrets.get(SecretStore.webhook(webhook.id))?.let {
            return ResolvedDestination.Ready(webhook.url, mode, it)
        }
        // Bearer puts the secret on the wire, so a signing secret is never reused for it.
        if (mode == WebhookAuthMode.BEARER && settings.authMode != WebhookAuthMode.BEARER) {
            return ResolvedDestination.Unavailable(NO_SECRET, true)
        }
        return withDefaultSecret(webhook.url, mode)
    }

    private fun withDefaultSecret(url: String, mode: WebhookAuthMode): ResolvedDestination {
        val secret = settings.defaultSecretFor(mode)
            ?: return ResolvedDestination.Unavailable(NO_SECRET, true)
        return ResolvedDestination.Ready(url, mode, secret)
    }

    companion object {
        const val NO_SECRET = "No secret is set, enter it on the phone"
    }
}

package me.capcom.smsgateway.ui.grokbot

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ViewConnectionBinding
import me.capcom.smsgateway.modules.setup.WebhookImport
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

/** Name, URL, key and auth mode of a bot. Shared by the setup and the bot editor. */
class ConnectionForm(private val binding: ViewConnectionBinding) {
    private val context: Context = binding.root.context

    val secret: String
        get() = binding.editSecret.text?.toString().orEmpty()

    init {
        binding.buttonPaste.setOnClickListener { paste() }
    }

    fun show(target: WebhookTarget, hasSecret: Boolean) {
        binding.editName.setText(target.name)
        binding.editUrl.setText(target.url)
        showAuthMode(target.authMode)
        showSecretState(hasSecret)
    }

    /** The stored key is never shown again, so there is nothing to put into the field. */
    fun showSecretState(hasSecret: Boolean) {
        binding.editSecret.text = null
        binding.layoutSecret.helperText = context.getString(
            if (hasSecret) R.string.connection_secret_kept else R.string.connection_secret_hint
        )
    }

    fun applyTo(target: WebhookTarget): WebhookTarget = target.copy(
        name = binding.editName.text?.toString().orEmpty(),
        url = binding.editUrl.text?.toString().orEmpty(),
        authMode = authMode(),
    )

    private fun authMode(): WebhookAuthMode = when (binding.radioAuth.checkedRadioButtonId) {
        R.id.radioBearer -> WebhookAuthMode.BEARER
        R.id.radioLegacy -> WebhookAuthMode.LEGACY_SMSGATE
        else -> WebhookAuthMode.GROKBOT_HMAC
    }

    private fun showAuthMode(mode: WebhookAuthMode) = binding.radioAuth.check(
        when (mode) {
            WebhookAuthMode.GROKBOT_HMAC -> R.id.radioHmac
            WebhookAuthMode.BEARER -> R.id.radioBearer
            WebhookAuthMode.LEGACY_SMSGATE -> R.id.radioLegacy
        }
    )

    private fun paste() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        val imported = WebhookImport.parse(text)

        imported.url?.let(binding.editUrl::setText)
        imported.secret?.let(binding.editSecret::setText)

        val message = if (imported.url == null && imported.secret == null) {
            R.string.connection_paste_nothing
        } else {
            R.string.connection_pasted
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

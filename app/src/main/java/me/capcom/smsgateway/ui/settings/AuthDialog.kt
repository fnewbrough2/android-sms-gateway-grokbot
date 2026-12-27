package me.capcom.smsgateway.ui.settings

import android.content.Context
import android.view.LayoutInflater
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.DialogAuthBinding
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.ui.hideFromCapture

/** Auth mode and secret of a registered webhook, or of the default for all of them. */
object AuthDialog {
    /**
     * @param mode null selects "same as the default"
     * @param secret shown in the field, null leaves it empty
     * @param resetSecret label of a button that reports an empty secret
     * @param onSave gets a null secret when the field was left empty, and may throw
     * [IllegalArgumentException] with a message for the user
     */
    fun show(
        context: Context,
        title: String,
        mode: WebhookAuthMode?,
        hint: String,
        secret: String? = null,
        allowDefaultMode: Boolean = false,
        @StringRes resetSecret: Int? = null,
        onCopyId: (() -> Unit)? = null,
        onSave: (WebhookAuthMode?, String?) -> Unit,
    ) {
        val binding = DialogAuthBinding.inflate(LayoutInflater.from(context))
        binding.radioDefault.isVisible = allowDefaultMode
        binding.radioAuth.check(
            when (mode) {
                null -> R.id.radioDefault
                WebhookAuthMode.GROKBOT_HMAC -> R.id.radioHmac
                WebhookAuthMode.BEARER -> R.id.radioBearer
                WebhookAuthMode.LEGACY_SMSGATE -> R.id.radioLegacy
            }
        )
        binding.layoutSecret.helperText = hint
        binding.editSecret.setText(secret)

        fun selectedMode() = when (binding.radioAuth.checkedRadioButtonId) {
            R.id.radioHmac -> WebhookAuthMode.GROKBOT_HMAC
            R.id.radioBearer -> WebhookAuthMode.BEARER
            R.id.radioLegacy -> WebhookAuthMode.LEGACY_SMSGATE
            else -> null
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(binding.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .apply {
                when {
                    resetSecret != null ->
                        setNeutralButton(resetSecret) { _, _ -> onSave(selectedMode(), "") }

                    onCopyId != null -> setNeutralButton(R.string.copy_id) { _, _ -> onCopyId() }
                }
            }
            .create()
        dialog.window?.hideFromCapture()
        dialog.show()

        // Set after show(), so that a rejected secret doesn't close the dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                onSave(selectedMode(), binding.editSecret.text?.toString()?.ifBlank { null })
                dialog.dismiss()
            } catch (e: IllegalArgumentException) {
                Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
            }
        }
    }
}

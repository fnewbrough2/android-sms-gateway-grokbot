package me.capcom.smsgateway.ui.settings

import android.os.Bundle
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSecret
import org.koin.android.ext.android.inject

class WebhooksSettingsFragment : BasePreferenceFragment() {
    private val settings: WebhooksSettings by inject()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.webhooks_preferences, rootKey)
        showDefaultSecretState()
        findPreference<Preference>(DEFAULT_SECRET)?.setOnPreferenceClickListener {
            editDefaultSecret()
            true
        }
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference.key == "webhooks.retry_count") {
            (preference as EditTextPreference).setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_NUMBER
                it.setSelectAllOnFocus(true)
                it.selectAll()
            }
        }

        super.onDisplayPreferenceDialog(preference)
    }

    private fun showDefaultSecretState() {
        findPreference<Preference>(DEFAULT_SECRET)?.setSummary(
            if (settings.defaultSecret != null) R.string.default_secret_set
            else R.string.default_secret_not_set
        )
    }

    /** Shows the secret, because a generated one has to be copied to the receiver. */
    private fun editDefaultSecret() {
        AuthDialog.show(
            context = requireContext(),
            title = getString(R.string.default_secret),
            mode = settings.authMode,
            secret = settings.defaultSecretFor(settings.authMode),
            hint = getString(R.string.default_secret_hint),
        ) { mode, secret ->
            mode?.let { settings.authMode = it }
            secret?.takeIf { it.isNotBlank() }
                ?.let { settings.defaultSecret = WebhookSecret.normalize(it) }
            findPreference<ListPreference>("webhooks.${WebhooksSettings.AUTH_MODE}")?.value =
                settings.authMode.name
            showDefaultSecretState()
        }
    }

    companion object {
        private const val DEFAULT_SECRET = "transient.default_secret"
    }
}

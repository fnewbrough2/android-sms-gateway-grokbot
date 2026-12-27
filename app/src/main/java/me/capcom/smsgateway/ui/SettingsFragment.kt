package me.capcom.smsgateway.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import me.capcom.smsgateway.BuildConfig
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.R
import me.capcom.smsgateway.helpers.LocaleHelper
import me.capcom.smsgateway.modules.auto.AutoStatusSettings
import me.capcom.smsgateway.modules.auto.GrokBotAutoStatusService
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.ui.grokbot.GrokBotActivity
import org.koin.android.ext.android.inject

class SettingsFragment : PreferenceFragmentCompat() {
    private val orchestrator: OrchestratorService by inject()
    private val encryption: EncryptionSettings by inject()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.root_preferences, rootKey)

        findPreference<EditTextPreference>("encryption.passphrase")
            ?.edits(encryption::passphrase, encryption::passphrase::set)

        findPreference<Preference>("transient.app_version")?.summary =
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            findPreference<Preference>("system")?.isEnabled = false
            findPreference<Preference>("system.disable_battery_optimizations")?.summary =
                getString(R.string.battery_optimization_is_not_supported_on_this_device)
        } else {
            findPreference<Preference>("system.disable_battery_optimizations")?.summary =
                if (isIgnoringBatteryOptimizations()) getString(R.string.disabled) else getString(R.string.enabled)
        }

        findPreference<Preference>("app.language")?.setOnPreferenceChangeListener { _, newValue ->
            LocaleHelper.setLocale(requireContext(), newValue as String)
            val intent =
                MainActivity.starter(requireContext(), MainActivity.TAB_INDEX_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            startActivity(intent)
            requireActivity().finish()
            false
        }

        findPreference<Preference>("localserver.ENABLED")?.setOnPreferenceChangeListener { _, _ ->
            if (orchestrator.isRunning) {
                Toast.makeText(requireContext(), R.string.restart_service_to_apply, Toast.LENGTH_LONG).show()
            }
            true
        }

        findPreference<Preference>(AutoStatusSettings.KEY)?.setOnPreferenceChangeListener { _, newValue ->
            GrokBotAutoStatusService.setAvailable(requireContext(), newValue as Boolean)
            true
        }
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference.key == "encryption.passphrase") {
            (preference as EditTextPreference).setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                it.setSelectAllOnFocus(true)
                it.selectAll()
            }
            return SecretPreferenceDialogFragment.show(this, preference)
        }

        if (preference.key == "ping.interval_seconds"
            || preference.key == "logs.lifetime_days"
        ) {
            (preference as EditTextPreference).setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_NUMBER
                it.setSelectAllOnFocus(true)
                it.selectAll()
            }
        }

        super.onDisplayPreferenceDialog(preference)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == "system.disable_battery_optimizations") {
            requestIgnoreBatteryOptimizations()
            return true
        }
        if (preference.key == "grokbot.targets") {
            (requireActivity() as MainActivity).showTab(MainActivity.TAB_INDEX_BOTS)
            return true
        }
        GROK_BOT_SCREENS[preference.key]?.let {
            GrokBotActivity.start(requireContext(), it)
            return true
        }

        return super.onPreferenceTreeClick(preference)
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Toast.makeText(
                requireContext(),
                getString(R.string.battery_optimization_is_not_supported_on_this_device),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        if (isIgnoringBatteryOptimizations()) {
            Toast.makeText(
                requireContext(),
                getString(R.string.battery_optimization_already_disabled),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        intent.data = Uri.parse("package:${requireContext().packageName}")
        startActivity(intent)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun isIgnoringBatteryOptimizations(): Boolean {
        val powerManager = requireContext().getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(requireContext().packageName)
    }

    companion object {
        private val GROK_BOT_SCREENS = mapOf(
            "grokbot.setup" to GrokBotActivity.Screen.Setup,
            "grokbot.filters" to GrokBotActivity.Screen.Filters,
            "grokbot.deliveries" to GrokBotActivity.Screen.Deliveries,
        )

        fun newInstance() = SettingsFragment()
    }
}
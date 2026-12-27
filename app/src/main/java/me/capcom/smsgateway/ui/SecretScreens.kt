package me.capcom.smsgateway.ui

import android.app.Dialog
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.view.Window
import android.view.WindowManager
import androidx.preference.EditTextPreference
import androidx.preference.EditTextPreferenceDialogFragmentCompat
import androidx.preference.Preference
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceDialogFragmentCompat
import androidx.preference.PreferenceFragmentCompat

/** Keeps the window out of screenshots, screen recordings and the list of recent apps. */
fun Window.hideFromCapture() = addFlags(WindowManager.LayoutParams.FLAG_SECURE)

/** The text without a copy in a String, which nobody could wipe. */
fun Editable.toCharArray() = CharArray(length).also { TextUtils.getChars(this, 0, length, it, 0) }

/** Lets a preference edit a value that isn't in the shared preferences. */
fun EditTextPreference.edits(read: () -> String?, write: (String?) -> Unit) {
    preferenceDataStore = object : PreferenceDataStore() {
        override fun getString(key: String, defValue: String?): String? = read() ?: defValue
        override fun putString(key: String, value: String?) = write(value)
    }
    text = read()
}

/** The normal dialog of an [EditTextPreference], hidden from screenshots. */
class SecretPreferenceDialogFragment : EditTextPreferenceDialogFragmentCompat() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).apply { window?.hideFromCapture() }

    companion object {
        private const val TAG = "secret_preference"

        fun show(fragment: PreferenceFragmentCompat, preference: Preference) {
            val manager = fragment.parentFragmentManager
            if (manager.findFragmentByTag(TAG) != null) return

            SecretPreferenceDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(PreferenceDialogFragmentCompat.ARG_KEY, preference.key)
                }
                // The base class finds the preference through its target.
                @Suppress("DEPRECATION")
                setTargetFragment(fragment, 0)
            }.show(manager, TAG)
        }
    }
}

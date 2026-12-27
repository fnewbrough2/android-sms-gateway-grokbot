package me.capcom.smsgateway.ui.grokbot.configexport

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.DialogExportConfigBinding
import me.capcom.smsgateway.modules.gbconfig.GbConfigEnvelope
import me.capcom.smsgateway.ui.hideFromCapture
import me.capcom.smsgateway.ui.toCharArray
import org.koin.androidx.viewmodel.ext.android.viewModel

/** Asks whether the file gets the keys, and for the passphrase that protects them. */
class ConfigExportDialogFragment : DialogFragment() {
    private val viewModel: ConfigExportViewModel by viewModel(ownerProducer = { requireParentFragment() })

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogExportConfigBinding.inflate(layoutInflater)
        binding.radioGroup.setOnCheckedChangeListener { _, _ -> binding.showPassphrase() }
        binding.editPassphrase.doAfterTextChanged { binding.layoutPassphrase.error = null }
        binding.editRepeat.doAfterTextChanged { binding.layoutRepeat.error = null }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.export_title)
            .setView(binding.root)
            .setPositiveButton(R.string.export_choose_place, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.window?.hideFromCapture()
        dialog.setOnShowListener {
            // After a rotation the choice is back by now.
            binding.showPassphrase()
            // Set here, so that a rejected passphrase doesn't close the dialog.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (binding.radioPlain.isChecked) {
                    viewModel.prepare(null)
                    dismiss()
                } else {
                    binding.takePassphrase()?.let {
                        viewModel.prepare(it)
                        dismiss()
                    }
                }
            }
        }
        return dialog
    }

    private fun DialogExportConfigBinding.showPassphrase() {
        groupPassphrase.isVisible = radioEncrypted.isChecked
    }

    /** Null after telling the user what is wrong. */
    private fun DialogExportConfigBinding.takePassphrase(): CharArray? {
        val passphrase = editPassphrase.text?.toCharArray() ?: return null
        val repeated = editRepeat.text?.toCharArray() ?: return null
        val isSame = passphrase.contentEquals(repeated)
        repeated.fill('\u0000')

        when {
            passphrase.size < GbConfigEnvelope.MIN_PASSPHRASE -> layoutPassphrase.error =
                getString(R.string.export_passphrase_short, GbConfigEnvelope.MIN_PASSPHRASE)

            !isSame -> layoutRepeat.error = getString(R.string.export_passphrase_different)
            else -> {
                editPassphrase.text?.clear()
                editRepeat.text?.clear()
                return passphrase
            }
        }
        passphrase.fill('\u0000')
        return null
    }
}

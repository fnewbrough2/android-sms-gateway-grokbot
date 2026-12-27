package me.capcom.smsgateway.ui.grokbot

import android.app.Dialog
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.DialogSetSecretBinding
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.ui.hideFromCapture
import org.koin.android.ext.android.inject

/** Asks for the one thing that a config file without secrets leaves open. */
class SetSecretDialogFragment : DialogFragment() {
    private val targets: WebhookTargetsService by inject()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogSetSecretBinding.inflate(layoutInflater)
        val name = requireArguments().getString(ARG_NAME)
        binding.editSecret.doAfterTextChanged { binding.layoutSecret.error = null }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.bot_set_secret_for, name))
            .setView(binding.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.window?.hideFromCapture()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.setOnShowListener {
            binding.editSecret.requestFocus()
            // Set here, so that a rejected secret doesn't close the dialog.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    targets.setSecret(
                        requireNotNull(requireArguments().getString(ARG_ID)),
                        binding.editSecret.text?.toString().orEmpty()
                    )
                    dismiss()
                } catch (e: Exception) {
                    binding.layoutSecret.error = e.message ?: e.toString()
                }
            }
        }
        return dialog
    }

    companion object {
        private const val ARG_ID = "id"
        private const val ARG_NAME = "name"

        fun newInstance(id: String, name: String) = SetSecretDialogFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_ID, id)
                putString(ARG_NAME, name)
            }
        }
    }
}

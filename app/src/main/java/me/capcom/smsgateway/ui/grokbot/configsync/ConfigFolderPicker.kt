package me.capcom.smsgateway.ui.grokbot.configsync

import android.content.ActivityNotFoundException
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import me.capcom.smsgateway.R

/** Android's folder picker for a screen. Create it together with the fragment. */
class ConfigFolderPicker(private val fragment: Fragment, private val viewModel: () -> ConfigSyncViewModel) {
    private val launcher =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree == null) return@registerForActivityResult
            try {
                viewModel().selectFolder(tree)
            } catch (e: SecurityException) {
                explain(R.string.sync_folder_refused)
            }
        }

    fun open() = try {
        launcher.launch(viewModel().folderSuggestion)
    } catch (e: ActivityNotFoundException) {
        explain(R.string.sync_no_picker)
    }

    private fun explain(text: Int) =
        Snackbar.make(fragment.requireView(), text, Snackbar.LENGTH_LONG).show()
}

package me.capcom.smsgateway.ui.grokbot

import android.content.ClipData
import android.content.ClipboardManager
import android.view.View
import com.google.android.material.snackbar.Snackbar
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.setup.SetupPrompt

private const val CONFIRMATION_MS = 6000

/** @receiver the button. The confirmation is above it, because Android shows the clipboard at the bottom. */
fun View.copySetupPrompt() {
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.setup_prompt_label), SetupPrompt.build()))
    Snackbar.make(this, R.string.setup_prompt_copied, CONFIRMATION_MS)
        .setTextMaxLines(4)
        .setAnchorView(this)
        .show()
}

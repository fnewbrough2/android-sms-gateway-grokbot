package me.capcom.smsgateway.ui.grokbot.configimport

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.helpers.LocaleHelper
import me.capcom.smsgateway.ui.hideFromCapture
import org.koin.androidx.viewmodel.ext.android.viewModel

/**
 * Opens a config that was tapped in another app, such as Google Drive or My Files. Any app can
 * start this, so nothing is imported before the user confirms the preview.
 */
class ConfigImportActivity : AppCompatActivity() {
    private val viewModel: ConfigImportViewModel by viewModel()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.onAttach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.hideFromCapture()

        supportFragmentManager.setFragmentResultListener(ConfigImportSheet.RESULT, this) { _, result ->
            if (result.getBoolean(ConfigImportSheet.IS_IMPORTED)) showBots()
            finish()
        }

        if (savedInstanceState != null) return
        val uri = intent.data
        // Only content URIs come with a permission from the app that sent them.
        if (intent.action != Intent.ACTION_VIEW || uri?.scheme != ContentResolver.SCHEME_CONTENT) {
            finish()
            return
        }
        viewModel.load(uri)
        ConfigImportSheet.show(supportFragmentManager)
    }

    private fun showBots() = startActivity(
        MainActivity.starter(this, MainActivity.TAB_INDEX_BOTS).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
    )
}

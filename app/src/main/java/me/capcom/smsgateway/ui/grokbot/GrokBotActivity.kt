package me.capcom.smsgateway.ui.grokbot

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ActivityGrokbotBinding
import me.capcom.smsgateway.helpers.LocaleHelper
import me.capcom.smsgateway.ui.grokbot.configimport.QrScanFragment
import me.capcom.smsgateway.ui.grokbot.configsync.ConfigSyncFragment
import me.capcom.smsgateway.ui.settings.WebhookQueueListFragment
import me.capcom.smsgateway.ui.setUpEdgeToEdge

/** Hosts the bot setup, bot editor, QR scanner, config sync, filter and delivery log screens. */
class GrokBotActivity : AppCompatActivity() {
    enum class Screen(@StringRes val title: Int, val create: (Intent) -> Fragment) {
        Setup(R.string.setup_title, { SetupFragment() }),
        Bot(R.string.bot_edit_title, { TargetEditFragment.newInstance(it.getStringExtra(EXTRA_BOT_ID)) }),
        ScanConfig(R.string.scan_title, { QrScanFragment() }),
        ConfigSync(R.string.sync_title, { ConfigSyncFragment() }),
        Filters(R.string.filters_title, { FiltersFragment() }),
        Deliveries(R.string.deliveries_title, { WebhookQueueListFragment() }),
        Routes(R.string.routes_title, { RoutingRulesFragment() }),
        WebhookFilters(R.string.filters_webhook_title, { WebhookFiltersFragment() }),
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.onAttach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val binding = ActivityGrokbotBinding.inflate(layoutInflater)
        setUpEdgeToEdge(binding.root)
        setContentView(binding.root)

        val screen = Screen.entries[intent.getIntExtra(EXTRA_SCREEN, 0)]
        binding.toolbar.setTitle(screen.title)
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        if (savedInstanceState == null) {
            supportFragmentManager.commit { replace(R.id.container, screen.create(intent)) }
        }
    }

    companion object {
        private const val EXTRA_SCREEN = "screen"

        private const val EXTRA_BOT_ID = "botId"

        fun start(context: Context, screen: Screen) = context.startActivity(intent(context, screen))

        /** @param id null adds a new bot */
        fun startBot(context: Context, id: String?) =
            context.startActivity(intent(context, Screen.Bot).putExtra(EXTRA_BOT_ID, id))

        private fun intent(context: Context, screen: Screen) =
            Intent(context, GrokBotActivity::class.java).putExtra(EXTRA_SCREEN, screen.ordinal)
    }
}

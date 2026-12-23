package me.capcom.smsgateway

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.capcom.smsgateway.databinding.ActivityMainBinding
import me.capcom.smsgateway.ui.HolderFragment
import me.capcom.smsgateway.ui.HomeFragment
import me.capcom.smsgateway.ui.SettingsFragment
import me.capcom.smsgateway.helpers.LocaleHelper
import me.capcom.smsgateway.modules.gbconfig.sync.StandardFolder
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.services.ForegroundServices
import me.capcom.smsgateway.ui.grokbot.BotDirectoryFragment
import me.capcom.smsgateway.ui.setUpEdgeToEdge
import org.koin.android.ext.android.inject

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val foregroundServices: ForegroundServices by inject()
    private val standardFolder: StandardFolder by inject()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.onAttach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setUpEdgeToEdge(binding.root)
        setContentView(binding.root)

        val adapter = FragmentsAdapter(this)
        binding.viewPager.adapter = adapter

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            when (position) {
                TAB_INDEX_HOME -> tab.apply {
                    text = getString(R.string.tab_text_home)
                    setIcon(R.drawable.ic_home)
                }

                TAB_INDEX_BOTS -> tab.apply {
                    text = getString(R.string.grokbot_title)
                    setIcon(R.drawable.ic_webhook)
                }

                TAB_INDEX_MESSAGES -> tab.apply {
                    text = getString(R.string.tab_text_messages)
                    setIcon(R.drawable.ic_sms)
                }

                TAB_INDEX_SETTINGS -> tab.apply {
                    text = getString(R.string.tab_text_settings)
                    setIcon(R.drawable.ic_advanced)
                }
            }
        }.attach()

        processIntent(intent)

        lifecycleScope.launch(Dispatchers.IO) { standardFolder.ensureExists() }
    }

    override fun onResume() {
        super.onResume()
        // Foreground services may always be started while the app is visible.
        foregroundServices.resumeRefused()
        MessagesNotificationListener.ensureBound(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(intent: Intent) {
        showTab(intent.getIntExtra(EXTRA_TAB_INDEX, TAB_INDEX_HOME))
    }

    fun showTab(index: Int) {
        binding.viewPager.currentItem = index
    }

    class FragmentsAdapter(activity: AppCompatActivity) :
        androidx.viewpager2.adapter.FragmentStateAdapter(activity) {

        override fun getItemCount(): Int = 4

        override fun createFragment(position: Int): Fragment {
            return when (position) {
                TAB_INDEX_HOME -> HomeFragment.newInstance()
                TAB_INDEX_BOTS -> BotDirectoryFragment()
                TAB_INDEX_MESSAGES -> HolderFragment.newInstance()
                else -> SettingsFragment.newInstance()
            }
        }

    }

    companion object {
        const val TAB_INDEX_HOME = 0
        const val TAB_INDEX_BOTS = 1
        const val TAB_INDEX_MESSAGES = 2
        const val TAB_INDEX_SETTINGS = 3

        private const val EXTRA_TAB_INDEX = "tabIndex"

        fun starter(context: Context, tabIndex: Int): Intent {
            return Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_TAB_INDEX, tabIndex)
            }
        }
    }
}
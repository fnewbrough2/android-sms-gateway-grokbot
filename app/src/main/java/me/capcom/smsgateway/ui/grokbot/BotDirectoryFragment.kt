package me.capcom.smsgateway.ui.grokbot

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentBotDirectoryBinding
import me.capcom.smsgateway.modules.auto.AutoStatusLibrary
import me.capcom.smsgateway.modules.auto.AutoTab
import me.capcom.smsgateway.modules.auto.Speaker
import me.capcom.smsgateway.modules.gbconfig.sync.SyncedConfig
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.setup.PingReport
import me.capcom.smsgateway.ui.grokbot.configexport.ConfigExportDialogFragment
import me.capcom.smsgateway.ui.grokbot.configexport.ConfigExportViewModel
import me.capcom.smsgateway.ui.grokbot.configimport.ConfigImportSheet
import me.capcom.smsgateway.ui.grokbot.configimport.ConfigImportViewModel
import me.capcom.smsgateway.ui.grokbot.configsync.ConfigFolderPicker
import me.capcom.smsgateway.ui.grokbot.configsync.ConfigSyncViewModel
import me.capcom.smsgateway.ui.grokbot.configsync.ConfigSyncViewModel.SyncResult
import me.capcom.smsgateway.ui.grokbot.configsync.folderText
import me.capcom.smsgateway.ui.grokbot.configsync.urlText
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel

/** The Grok Bot tab: every bot with its state, and the ways to add one. */
class BotDirectoryFragment : Fragment() {
    private var _binding: FragmentBotDirectoryBinding? = null
    private val binding get() = _binding!!

    private val viewModel: BotDirectoryViewModel by viewModel()
    private val voiceIntros: BotVoiceIntros by inject()
    private val autoLibrary: AutoStatusLibrary by inject()
    private var speaker: Speaker? = null
    private var playingId: String? = null
    private var previewToken = 0
    private val import: ConfigImportViewModel by activityViewModel()
    private val sync: ConfigSyncViewModel by viewModel()
    private val export: ConfigExportViewModel by viewModel()
    private val folderPicker = ConfigFolderPicker(this) { sync }

    private val adapter = BotCardAdapter(object : BotCardAdapter.Listener {
        override fun onOpen(card: BotCard) =
            GrokBotActivity.startBot(requireContext(), card.bot.id)

        override fun onEnabled(card: BotCard, enabled: Boolean) =
            viewModel.setEnabled(card.bot, enabled)

        override fun onDefault(card: BotCard) = viewModel.setDefault(card.bot)
        override fun onPing(card: BotCard) = viewModel.ping(card.bot)

        override fun onSetSecret(card: BotCard) =
            SetSecretDialogFragment.newInstance(card.bot.id, card.bot.name)
                .show(childFragmentManager, null)

        override fun onPreview(card: BotCard) = preview(card)
    })

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        import.load(uri)
        ConfigImportSheet.show(childFragmentManager)
    }

    private val placePicker = registerForActivityResult(ActivityResultContracts.CreateDocument(EXPORT_TYPE)) {
        export.save(it)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBotDirectoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        speaker = Speaker(requireContext(), previewListener)
        // A changed card would fade out and in again, for example at every ping.
        binding.list.itemAnimator = null

        binding.buttonImport.setOnClickListener { filePicker.launch(CONFIG_TYPES) }
        binding.buttonScan.setOnClickListener {
            GrokBotActivity.start(requireContext(), GrokBotActivity.Screen.ScanConfig)
        }
        binding.buttonAdd.setOnClickListener { GrokBotActivity.startBot(requireContext(), null) }
        binding.buttonRoutes.setOnClickListener {
            GrokBotActivity.start(requireContext(), GrokBotActivity.Screen.Routes)
        }
        binding.buttonFilters.setOnClickListener {
            GrokBotActivity.start(requireContext(), GrokBotActivity.Screen.WebhookFilters)
        }

        binding.buttonExport.setOnClickListener {
            ConfigExportDialogFragment().show(childFragmentManager, null)
        }
        export.isWorking.observe(viewLifecycleOwner) {
            binding.buttonExport.isEnabled = !it
            binding.buttonExport.setText(if (it) R.string.export_working else R.string.export_open)
        }

        binding.buttonCopyPrompt.setOnClickListener { it.copySetupPrompt() }
        binding.buttonSync.setOnClickListener {
            if (sync.state.value?.isSetUp == true) sync.syncNow() else folderPicker.open()
        }
        binding.buttonSyncSettings.setOnClickListener {
            GrokBotActivity.start(requireContext(), GrokBotActivity.Screen.ConfigSync)
        }
        binding.cardNews.setOnClickListener { review(sync.state.value?.news) }
        binding.buttonDismissNews.setOnClickListener { sync.dismissNews() }
        childFragmentManager.setFragmentResultListener(ConfigImportSheet.RESULT, viewLifecycleOwner) { _, _ ->
            sync.refresh()
        }
        sync.state.observe(viewLifecycleOwner, ::showSync)

        viewModel.bots.observe(viewLifecycleOwner) { bots ->
            adapter.submitList(bots)
            binding.layoutEmpty.isVisible = bots.isEmpty()
            binding.textNoDefault.isVisible = bots.isNotEmpty() && bots.none { it.bot.isDefault }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            // An outcome from the time in the background waits until somebody can see it.
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { sync.syncResults.collect(::showSyncResult) }
                launch { export.events.collect(::showExport) }
                viewModel.pingOutcomes.collect(::showOutcome)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sync.refresh()
        // "2 minutes ago" gets old.
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    private fun showSync(state: ConfigSyncViewModel.State) = with(binding) {
        textSync.text = listOfNotNull(state.folderText(requireContext()), state.urlText(requireContext()))
            .joinToString("\n")
            .ifEmpty { getString(R.string.sync_hint) }
        buttonSync.setText(if (state.isSetUp) R.string.sync_now else R.string.sync_set_folder)
        buttonSync.isEnabled = !state.isSyncing

        cardNews.isVisible = state.news != null
        textNews.text = getString(R.string.sync_news, state.folderName)
    }

    private fun showSyncResult(result: SyncResult) {
        val text = when (result) {
            SyncResult.Found -> return review(sync.state.value?.toReview)
            // The reason is next to the button.
            SyncResult.Failed -> return
            SyncResult.AlreadyImported -> R.string.sync_nothing_new
            SyncResult.NoFile -> R.string.sync_nothing_found
        }
        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
    }

    private fun showExport(event: ConfigExportViewModel.Event) {
        val text = when (event) {
            is ConfigExportViewModel.Event.PickPlace -> return placePicker.launch(event.fileName)
            is ConfigExportViewModel.Event.Failed -> event.message
            is ConfigExportViewModel.Event.Saved -> getString(
                if (event.isEncrypted) R.string.export_saved_encrypted else R.string.export_saved
            )
        }
        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).apply { setTextMaxLines(4) }.show()
    }

    private fun review(config: SyncedConfig?) {
        import.load(config ?: return)
        ConfigImportSheet.show(childFragmentManager)
    }

    private fun showOutcome(outcome: PingOutcome) {
        val result = outcome.result
        val advice = PingReport.advice(result, outcome.bot.authMode)?.let(::getString)
        val text = listOfNotNull(
            "${outcome.bot.name}: ${result.summary(requireContext())}",
            result.error.takeIf { !result.isSuccess && result.httpCode == null },
            advice,
        ).joinToString("\n")

        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).apply {
            setTextMaxLines(6)
            if (!result.isSuccess) {
                duration = 10_000
                setAction(R.string.bot_edit) {
                    GrokBotActivity.startBot(it.context, outcome.bot.id)
                }
            }
        }.show()
    }

    private val previewListener = object : Speaker.Listener {
        override fun onSpeaking() = showPlaying()

        override fun onFinished(problem: Speaker.Problem?) {
            playingId = null
            showPlaying()
            val text = when (problem) {
                Speaker.Problem.NoVoice -> R.string.auto_no_voice
                Speaker.Problem.NoFocus -> R.string.auto_no_focus
                null -> return
            }
            if (_binding != null) Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
        }
    }

    /** Plays the stored introduction, or reads the same sentence Android Auto would. */
    private fun preview(card: BotCard) {
        val player = speaker ?: return
        if (playingId == card.bot.id) {
            previewToken++
            player.stop()
            playingId = null
            showPlaying()
            return
        }
        val token = ++previewToken
        player.stop()
        playingId = card.bot.id
        showPlaying()
        viewLifecycleOwner.lifecycleScope.launch {
            val (clip, speech) = withContext(Dispatchers.IO) {
                voiceIntros.get(card.bot.id) to autoLibrary.entry("${AutoTab.Bots.id}/${card.bot.id}")?.speech
            }
            if (token != previewToken || !isAdded) return@launch
            val sentence = speech ?: getString(
                if (card.bot.enabled) R.string.auto_say_bot_on_idle else R.string.auto_say_bot_off_idle,
                card.bot.name,
            )
            if (clip != null) player.play(clip.audio, clip.mimeType, sentence) else player.speak(sentence)
        }
    }

    private fun showPlaying() {
        adapter.playingId = playingId
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    override fun onStop() {
        // Leaving the list, or the app, must not keep talking.
        previewToken++
        speaker?.stop()
        playingId = null
        showPlaying()
        super.onStop()
    }

    override fun onDestroyView() {
        previewToken++
        speaker?.close()
        speaker = null
        playingId = null
        adapter.playingId = null
        super.onDestroyView()
        binding.list.adapter = null
        _binding = null
    }

    companion object {
        /** Any other type would make Android add its own ending to the file name. */
        private const val EXPORT_TYPE = "application/octet-stream"

        /**
         * Android has no type for `.gbconfig`, and file apps gray out what doesn't match. `.json`
         * is a text or an application type, depending on the app.
         */
        private val CONFIG_TYPES = arrayOf("application/*", "text/*")
    }
}

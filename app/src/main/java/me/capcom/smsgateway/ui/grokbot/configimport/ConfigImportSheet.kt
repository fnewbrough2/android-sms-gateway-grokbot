package me.capcom.smsgateway.ui.grokbot.configimport

import android.app.Dialog
import android.content.DialogInterface
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ItemImportBotBinding
import me.capcom.smsgateway.databinding.SheetConfigImportBinding
import me.capcom.smsgateway.modules.gbconfig.ImportPlan
import me.capcom.smsgateway.modules.gbconfig.PlannedBot
import me.capcom.smsgateway.ui.grokbot.configimport.ConfigImportViewModel.State
import me.capcom.smsgateway.ui.hideFromCapture
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/**
 * Passphrase, preview and confirmation. The host starts the import in the [ConfigImportViewModel]
 * of its activity and gets a fragment result when the sheet is gone.
 */
class ConfigImportSheet : BottomSheetDialogFragment() {
    private var _binding: SheetConfigImportBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ConfigImportViewModel by activityViewModel()
    private var isImported = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        (super.onCreateDialog(savedInstanceState) as BottomSheetDialog).apply {
            behavior.skipCollapsed = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            // A swipe is too easy to do by accident while scrolling or typing.
            behavior.isDraggable = false
            setCanceledOnTouchOutside(false)
            window?.hideFromCapture()
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetConfigImportBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val padding = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            // The sheet itself keeps clear of the navigation bar, but not of the keyboard.
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom -
                    insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            view.updatePadding(bottom = padding + keyboard.coerceAtLeast(0))
            insets
        }

        // Another app can start this screen, so it must not be able to cover the preview.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            dialog?.window?.setHideOverlayWindows(true)
        } else {
            binding.buttonImport.filterTouchesWhenObscured = true
        }

        binding.editPassphrase.doAfterTextChanged {
            binding.layoutPassphrase.error = null
            binding.buttonUnlock.isEnabled = !it.isNullOrEmpty()
        }
        binding.editPassphrase.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) unlock() }
        }
        binding.buttonUnlock.setOnClickListener { unlock() }
        binding.buttonImport.setOnClickListener { viewModel.apply() }
        binding.buttonCancel.setOnClickListener { dismiss() }

        viewModel.state.observe(viewLifecycleOwner, ::show)
    }

    private fun unlock() {
        val text = binding.editPassphrase.text ?: return
        if (text.isEmpty()) return
        val passphrase = CharArray(text.length)
        TextUtils.getChars(text, 0, text.length, passphrase, 0)
        text.clear()
        // It would cover the preview.
        dialog?.window?.let {
            WindowCompat.getInsetsController(it, binding.root).hide(WindowInsetsCompat.Type.ime())
        }
        viewModel.unlock(passphrase)
    }

    private fun show(state: State) {
        when (state) {
            // The app was restarted in the meantime, and the import with it.
            State.Idle -> return dismissAllowingStateLoss()
            is State.Done -> {
                isImported = true
                toast(state)
                return dismissAllowingStateLoss()
            }

            else -> Unit
        }

        isCancelable = state !is State.Working
        with(binding) {
            progress.isVisible = state is State.Working
            groupPassphrase.isVisible = state is State.Locked
            groupPreview.isVisible = state is State.Preview
            textMessage.isVisible = state is State.Failed
            buttonUnlock.isVisible = state is State.Locked
            buttonImport.isVisible = state is State.Preview
            buttonCancel.setText(if (state is State.Failed) R.string.close else R.string.cancel)

            when (state) {
                State.Working -> textTitle.setText(R.string.import_working)
                is State.Failed -> {
                    textTitle.setText(R.string.import_failed)
                    textMessage.text = state.message
                }

                is State.Locked -> {
                    textTitle.setText(R.string.import_locked)
                    buttonUnlock.isEnabled = !editPassphrase.text.isNullOrEmpty()
                    if (state.isWrong) {
                        layoutPassphrase.error = getString(R.string.import_wrong_passphrase)
                    }
                    editPassphrase.requestFocus()
                }

                is State.Preview -> show(state.plan, state.hasReadableSecrets)
                else -> Unit
            }
        }
    }

    private fun show(plan: ImportPlan, hasReadableSecrets: Boolean) = with(binding) {
        val texts = ImportTexts(requireContext())
        textTitle.text = texts.title(plan)
        textSummary.text = texts.summary(plan)
        textReadableSecrets.isVisible = hasReadableSecrets

        listBots.removeAllViews()
        plan.bots.forEach { bot ->
            ItemImportBotBinding.inflate(layoutInflater, listBots, true).apply {
                textName.text = bot.result.name
                textKind.text = texts.kind(bot)
                textDetails.text = texts.details(bot)
                textUrl.text = texts.url(bot)
                textKey.text = texts.key(bot)
                textKey.setTextColor(
                    ContextCompat.getColorStateList(
                        requireContext(),
                        if (bot.key == PlannedBot.Key.Missing) R.color.status_error else R.color.status_ok
                    )
                )
                textWarning.text = texts.warning(bot)
                textWarning.isVisible = textWarning.text.isNotEmpty()
            }
        }
    }

    private fun toast(done: State.Done) {
        val text = when {
            done.bots == 0 -> getString(R.string.import_done_filters)
            done.missingSecrets == 0 ->
                resources.getQuantityString(R.plurals.import_done, done.bots, done.bots)

            else -> resources.getQuantityString(
                R.plurals.import_done_missing, done.missingSecrets, done.missingSecrets
            )
        }
        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        // A rotation doesn't end up here.
        viewModel.reset()
        if (isAdded) {
            parentFragmentManager.setFragmentResult(
                RESULT, Bundle().apply { putBoolean(IS_IMPORTED, isImported) }
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val RESULT = "config_import"
        const val IS_IMPORTED = "imported"
        private const val TAG = "config_import"

        fun show(manager: FragmentManager) {
            if (manager.findFragmentByTag(TAG) == null) ConfigImportSheet().show(manager, TAG)
        }
    }
}

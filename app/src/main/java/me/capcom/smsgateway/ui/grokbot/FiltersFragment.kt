package me.capcom.smsgateway.ui.grokbot

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentFiltersBinding
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import org.koin.android.ext.android.inject

class FiltersFragment : Fragment() {
    private var _binding: FragmentFiltersBinding? = null
    private val binding get() = _binding!!

    private val settings: FilterSettings by inject()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFiltersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val range = FilterSettings.DEDUP_WINDOW_RANGE
        binding.editDedupWindow.doAfterTextChanged {
            binding.layoutDedupWindow.error =
                getString(R.string.filter_dedup_error, range.first, range.last)
                    .takeIf { dedupWindow() == null }
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // Set after the restore, which also triggers the listeners.
        binding.switchOtp.setOnCheckedChangeListener { _, _ -> save() }
        binding.switchShortCodes.setOnCheckedChangeListener { _, _ -> save() }
    }

    override fun onResume() {
        super.onResume()
        // An import can change the filters while this screen is in the background.
        if (read() != settings.rules) show(settings.rules)
        if (dedupWindow() != settings.dedupWindowSeconds) {
            binding.editDedupWindow.setText(settings.dedupWindowSeconds.toString())
        }
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    private fun save() {
        settings.rules = read()
        dedupWindow()?.let { settings.dedupWindowSeconds = it }
    }

    private fun show(rules: FilterRules) = with(binding) {
        editBlockedSenders.showLines(rules.blockedSenders)
        editAllowedSenders.showLines(rules.allowedSenders)
        editBlockedKeywords.showLines(rules.blockedKeywords)
        editRequiredPrefixes.showLines(rules.requiredPrefixes)
        editRequiredKeywords.showLines(rules.requiredKeywords)
        // Last, because a change saves what is in the fields.
        switchOtp.isChecked = rules.dropOneTimeCodes
        switchShortCodes.isChecked = rules.dropShortCodes
    }

    private fun dedupWindow(): Int? = binding.editDedupWindow.text?.toString()?.toIntOrNull()
        ?.takeIf { it in FilterSettings.DEDUP_WINDOW_RANGE }

    private fun read() = with(binding) {
        FilterRules(
            blockedSenders = editBlockedSenders.lines(),
            allowedSenders = editAllowedSenders.lines(),
            blockedKeywords = editBlockedKeywords.lines(),
            requiredPrefixes = editRequiredPrefixes.lines(),
            requiredKeywords = editRequiredKeywords.lines(),
            dropShortCodes = switchShortCodes.isChecked,
            dropOneTimeCodes = switchOtp.isChecked,
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

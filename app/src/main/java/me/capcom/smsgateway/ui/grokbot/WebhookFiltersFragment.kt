package me.capcom.smsgateway.ui.grokbot

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.DialogWebhookFilterBinding
import me.capcom.smsgateway.databinding.FragmentWebhookFiltersBinding
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import org.koin.android.ext.android.inject

/** Add, edit, enable and delete the rules that decide which inbound messages wake a bot. */
class WebhookFiltersFragment : Fragment() {
    private var _binding: FragmentWebhookFiltersBinding? = null
    private val binding get() = _binding!!

    private val settings: FilterSettings by inject()
    private val rules: WebhookFilterRulesService by inject()
    private var showing = false

    private val adapter = WebhookFilterAdapter(object : WebhookFilterAdapter.Listener {
        override fun onEdit(rule: WebhookFilterRule) = edit(rule)
        override fun onEnabled(rule: WebhookFilterRule, enabled: Boolean) {
            rules.setEnabled(rule.id, enabled)
            reload()
        }

        override fun onDelete(rule: WebhookFilterRule) = confirmDelete(rule)
    })

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentWebhookFiltersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        binding.list.itemAnimator = null
        binding.buttonAdd.setOnClickListener { edit(null) }
        binding.policy.setOnCheckedChangeListener { _, checkedId ->
            if (showing) return@setOnCheckedChangeListener
            settings.unmatchedPolicy = when (checkedId) {
                R.id.policyDrop -> UnmatchedPolicy.DROP_UNMATCHED
                else -> UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT
            }
        }
        binding.switchEcho.setOnCheckedChangeListener { _, checked ->
            if (!showing) settings.ignoreSelfEcho = checked
        }
    }

    override fun onResume() {
        super.onResume()
        showSettings()
        reload()
    }

    private fun showSettings() {
        showing = true
        binding.policyDefault.isChecked = settings.unmatchedPolicy != UnmatchedPolicy.DROP_UNMATCHED
        binding.policyDrop.isChecked = settings.unmatchedPolicy == UnmatchedPolicy.DROP_UNMATCHED
        binding.switchEcho.isChecked = settings.ignoreSelfEcho
        showing = false
    }

    private fun reload() {
        val saved = rules.getAll()
        adapter.submit(saved)
        binding.textEmpty.isVisible = saved.isEmpty()
    }

    private fun edit(current: WebhookFilterRule?) {
        val form = DialogWebhookFilterBinding.inflate(layoutInflater)
        form.actionBlock.isChecked = current?.action != WebhookFilterRule.ACTION_ALLOW
        form.actionAllow.isChecked = current?.action == WebhookFilterRule.ACTION_ALLOW
        form.matchSender.isChecked = current?.match != WebhookFilterRule.MATCH_KEYWORD &&
            current?.match != WebhookFilterRule.MATCH_PREFIX
        form.matchKeyword.isChecked = current?.match == WebhookFilterRule.MATCH_KEYWORD
        form.matchPrefix.isChecked = current?.match == WebhookFilterRule.MATCH_PREFIX
        form.editValue.setText(current?.value)
        form.editLabel.setText(current?.label)
        form.switchEnabled.isChecked = current?.enabled ?: true
        fun showHint() {
            form.layoutValue.helperText = getString(
                when {
                    form.matchKeyword.isChecked -> R.string.filters_webhook_keyword_hint
                    form.matchPrefix.isChecked -> R.string.filters_webhook_prefix_hint
                    else -> R.string.filters_webhook_sender_hint
                }
            )
        }
        form.match.setOnCheckedChangeListener { _, _ -> showHint() }
        showHint()

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (current == null) R.string.filters_webhook_add else R.string.filters_webhook_edit)
            .setView(form.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (save(form, current)) dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun save(form: DialogWebhookFilterBinding, current: WebhookFilterRule?): Boolean {
        val action = if (form.actionAllow.isChecked) {
            WebhookFilterRule.ACTION_ALLOW
        } else {
            WebhookFilterRule.ACTION_BLOCK
        }
        val match = when {
            form.matchKeyword.isChecked -> WebhookFilterRule.MATCH_KEYWORD
            form.matchPrefix.isChecked -> WebhookFilterRule.MATCH_PREFIX
            else -> WebhookFilterRule.MATCH_SENDER
        }
        val base = current ?: rules.newRule(action, match)
        return try {
            rules.save(
                base.copy(
                    action = action,
                    match = match,
                    enabled = form.switchEnabled.isChecked,
                    value = form.editValue.text?.toString().orEmpty(),
                    label = form.editLabel.text?.toString(),
                )
            )
            reload()
            true
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: getString(R.string.filters_webhook_invalid))
            false
        }
    }

    private fun confirmDelete(rule: WebhookFilterRule) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.filters_webhook_delete_confirm)
            .setPositiveButton(R.string.filters_webhook_delete) { _, _ ->
                rules.delete(rule.id)
                reload()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(text: String) =
        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    override fun onDestroyView() {
        super.onDestroyView()
        binding.list.adapter = null
        _binding = null
    }
}

package me.capcom.smsgateway.ui.grokbot

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.DialogRoutingRuleBinding
import me.capcom.smsgateway.databinding.FragmentRoutingRulesBinding
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import org.koin.android.ext.android.inject

/** Add, edit, enable and delete the contact and group rules that pick a bot. */
class RoutingRulesFragment : Fragment() {
    private var _binding: FragmentRoutingRulesBinding? = null
    private val binding get() = _binding!!

    private val rules: RoutingRulesService by inject()
    private val targets: WebhookTargetsService by inject()

    private val adapter = RoutingRuleAdapter(object : RoutingRuleAdapter.Listener {
        override fun onEdit(rule: RoutingRule) = edit(rule)
        override fun onEnabled(rule: RoutingRule, enabled: Boolean) {
            rules.setEnabled(rule.id, enabled)
            reload()
        }

        override fun onDelete(rule: RoutingRule) = confirmDelete(rule)
    })

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentRoutingRulesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        binding.list.itemAnimator = null
        binding.buttonAdd.setOnClickListener { edit(null) }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        val saved = rules.getAll()
        adapter.submit(saved, targets.getAll())
        binding.textEmpty.isVisible = saved.isEmpty()
    }

    private fun edit(current: RoutingRule?) {
        val bots = targets.getAll()
        if (bots.isEmpty()) {
            toast(getString(R.string.routes_need_bot))
            return
        }
        val form = DialogRoutingRuleBinding.inflate(layoutInflater)
        val ids = bots.map { it.id }
        form.spinnerBot.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            bots.map(WebhookTarget::name),
        )
        val selected = current?.targetBotId?.let(ids::indexOf)?.takeIf { it >= 0 } ?: 0
        form.spinnerBot.setSelection(selected)
        form.kindContact.isChecked = current?.kind != RoutingRule.KIND_GROUP
        form.kindGroup.isChecked = current?.kind == RoutingRule.KIND_GROUP
        form.editPhone.setText(current?.phone)
        form.editTitle.setText(current?.conversationTitle)
        form.editKey.setText(current?.conversationKey)
        form.editLabel.setText(current?.label)
        form.switchEnabled.isChecked = current?.enabled ?: true
        fun showKind() {
            val group = form.kindGroup.isChecked
            form.layoutPhone.isVisible = !group
            form.layoutTitle.isVisible = group
            form.layoutKey.isVisible = group
        }
        form.kind.setOnCheckedChangeListener { _, _ -> showKind() }
        showKind()

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (current == null) R.string.routes_add else R.string.routes_edit)
            .setView(form.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (save(form, current, ids)) dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun save(
        form: DialogRoutingRuleBinding,
        current: RoutingRule?,
        botIds: List<String>,
    ): Boolean {
        val kind = if (form.kindGroup.isChecked) RoutingRule.KIND_GROUP else RoutingRule.KIND_CONTACT
        val botId = botIds.getOrNull(form.spinnerBot.selectedItemPosition)
        if (botId == null) {
            toast(getString(R.string.routes_need_bot))
            return false
        }
        val base = current ?: rules.newRule(kind, botId)
        return try {
            rules.save(
                base.copy(
                    kind = kind,
                    enabled = form.switchEnabled.isChecked,
                    label = form.editLabel.text?.toString(),
                    phone = form.editPhone.text?.toString(),
                    conversationTitle = form.editTitle.text?.toString(),
                    conversationKey = form.editKey.text?.toString(),
                    targetBotId = botId,
                )
            )
            reload()
            true
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: getString(R.string.routes_invalid))
            false
        }
    }

    private fun confirmDelete(rule: RoutingRule) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.routes_delete_confirm)
            .setPositiveButton(R.string.routes_delete) { _, _ ->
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

package me.capcom.smsgateway.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentWebhooksListBinding
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.modules.webhooks.domain.WebHookDTO
import me.capcom.smsgateway.ui.adapters.WebhookAdapter
import org.koin.android.ext.android.inject

class WebhooksListFragment : Fragment() {
    private var _binding: FragmentWebhooksListBinding? = null
    private val binding get() = _binding!!

    private val webhookService: WebHooksService by inject()
    private val adapter: WebhookAdapter = WebhookAdapter(::showAuth)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentWebhooksListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupRecyclerView()
        loadWebhooks()
    }

    private fun setupRecyclerView() {
        binding.webhookList.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@WebhooksListFragment.adapter
            addItemDecoration(DividerItemDecoration(context, DividerItemDecoration.VERTICAL))
        }
    }

    private fun loadWebhooks() {
        val webhooks = webhookService.select(null)
        adapter.submitList(webhooks)
        binding.emptyState.isVisible = webhooks.isEmpty()
        binding.webhookList.isVisible = webhooks.isNotEmpty()
    }

    private fun showAuth(webhook: WebHookDTO) {
        val id = webhook.id ?: return
        AuthDialog.show(
            context = requireContext(),
            title = webhook.event.value,
            mode = webhook.authMode,
            allowDefaultMode = true,
            hint = getString(
                if (webhookService.hasOwnSecret(id)) R.string.webhook_secret_own
                else R.string.webhook_secret_default
            ),
            resetSecret = R.string.webhook_use_default_secret.takeIf { webhookService.hasOwnSecret(id) },
            onCopyId = { copyId(id) },
        ) { mode, secret ->
            webhookService.setAuth(id, mode, secret)
            loadWebhooks()
        }
    }

    private fun copyId(id: String) {
        requireContext().getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Webhook ID", id))
        Toast.makeText(requireContext(), R.string.id_copied, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

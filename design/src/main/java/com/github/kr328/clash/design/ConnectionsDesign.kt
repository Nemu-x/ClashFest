package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import android.widget.ArrayAdapter
import androidx.core.widget.addTextChangedListener
import com.github.kr328.clash.core.model.ConnectionTracker
import com.github.kr328.clash.core.model.ConnectionsSnapshot
import com.github.kr328.clash.core.model.FailedConnection
import com.github.kr328.clash.core.model.FailedConnectionsSnapshot
import com.github.kr328.clash.design.adapter.ConnectionsAdapter
import com.github.kr328.clash.design.databinding.DesignConnectionsBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.design.util.toBytesString
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ConnectionsDesign(context: Context) : Design<ConnectionsDesign.Request>(context) {
    enum class FilterMode {
        ALL,
        TCP,
        UDP,
        DIRECT,
        PROXY,
        REJECT,

        /** Not a filter of the live list: the connections that could not be opened. */
        FAILED,
    }

    sealed class Request {
        object OpenLogcat : Request()
        object OpenRequestHistory : Request()
        data class CloseConnection(val id: String) : Request()
        object CloseAllConnections : Request()
        object ReloadFailed : Request()
        object ClearFailed : Request()
    }

    private val binding = DesignConnectionsBinding
        .inflate(context.layoutInflater, context.root, false)

    private val adapter = ConnectionsAdapter { connection ->
        if (connection.id.isNotBlank()) {
            requests.trySend(Request.CloseConnection(connection.id))
        }
    }
    private var lastSnapshot: ConnectionsSnapshot = ConnectionsSnapshot()
    private var lastFailed: FailedConnectionsSnapshot = FailedConnectionsSnapshot()
    private var searchQuery: String = ""
    private var filterMode: FilterMode = FilterMode.ALL

    val showsFailed: Boolean
        get() = filterMode == FilterMode.FAILED

    override val root: View
        get() = binding.root

    init {
        binding.self = this
        binding.header.screenTitle.text = context.getString(R.string.connections_title)
        binding.connectionsList.adapter = adapter
        binding.btnConnectionsOpenLog.setOnClickListener {
            requests.trySend(Request.OpenLogcat)
        }
        binding.btnConnectionsOpenRequests.setOnClickListener {
            requests.trySend(Request.OpenRequestHistory)
        }
        binding.btnConnectionsCloseAll.setOnClickListener {
            if (showsFailed) {
                requests.trySend(Request.ClearFailed)
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(context)
                .setMessage(R.string.connections_close_all_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.connections_close_all) { _, _ ->
                    requests.trySend(Request.CloseAllConnections)
                }
                .show()
        }
        binding.connectionsSearch.addTextChangedListener {
            searchQuery = it?.toString().orEmpty()
            applyFilteredList()
        }
        val filterModes = FilterMode.values().toList()
        val filterLabels = listOf(
            context.getString(R.string.connections_filter_all),
            context.getString(R.string.connections_filter_tcp),
            context.getString(R.string.connections_filter_udp),
            context.getString(R.string.connections_filter_direct),
            context.getString(R.string.connections_filter_proxy),
            context.getString(R.string.connections_filter_reject),
            context.getString(R.string.connections_filter_failed),
        )
        binding.connectionsFilterDropdown.setAdapter(
            ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, filterLabels),
        )
        binding.connectionsFilterDropdown.setText(filterLabels[filterModes.indexOf(filterMode)], false)
        binding.connectionsFilterDropdown.setOnItemClickListener { _, _, position, _ ->
            filterMode = filterModes.getOrElse(position) { FilterMode.ALL }
            if (showsFailed) requests.trySend(Request.ReloadFailed)
            applyFilteredList()
        }
        renderSnapshot(ConnectionsSnapshot())
    }

    suspend fun patchSnapshot(snap: ConnectionsSnapshot) {
        withContext(Dispatchers.Main) {
            renderSnapshot(snap)
        }
    }

    suspend fun patchFailed(snap: FailedConnectionsSnapshot) {
        withContext(Dispatchers.Main) {
            lastFailed = snap
            if (showsFailed) applyFilteredList()
        }
    }

    private fun renderSnapshot(snap: ConnectionsSnapshot) {
        lastSnapshot = snap
        binding.connectionsActiveValue.text = snap.connections.size.toString()
        binding.connectionsUploadValue.text = snap.uploadTotal.toBytesString()
        binding.connectionsDownloadValue.text = snap.downloadTotal.toBytesString()
        binding.connectionsMemoryValue.text = snap.memory.toBytesString()
        applyFilteredList()
    }

    private fun applyFilteredList() {
        val q = searchQuery.trim().lowercase()
        val source = if (showsFailed) lastFailed.connections.asReversed().map(::asRow) else lastSnapshot.connections
        val list = source.filter { connection ->
            matchesFilter(connection) && (q.isEmpty() || matchesQuery(connection, q))
        }
        adapter.submit(list, if (showsFailed) lastFailed.connections.associateBy { it.id } else emptyMap())
        binding.btnConnectionsCloseAll.isEnabled = source.isNotEmpty()
        binding.btnConnectionsCloseAll.setText(
            if (showsFailed) R.string.connections_failed_clear else R.string.connections_close_all,
        )
        binding.connectionsEmptyHint.setText(
            if (showsFailed) R.string.connections_failed_empty else R.string.connections_empty_state,
        )
        val empty = list.isEmpty()
        binding.connectionsEmptyHint.visibility = if (empty) View.VISIBLE else View.GONE
        binding.connectionsList.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun asRow(failed: FailedConnection) = ConnectionTracker(
        id = failed.id,
        start = failed.start,
        rule = failed.rule,
        rulePayload = failed.rulePayload,
        chains = failed.chains,
        metadata = failed.metadata,
    )

    private fun matchesFilter(c: ConnectionTracker): Boolean {
        val network = c.metadata?.network?.lowercase().orEmpty()
        val rule = c.rule.lowercase()
        val chain = c.chains.joinToString(" ").lowercase()
        val providerChain = c.providerChains.joinToString(" ").lowercase()
        val direct = rule == "direct" || c.chains.any { it.equals("direct", ignoreCase = true) }
        val rejected = rule.contains("reject") ||
            chain.contains("reject") ||
            providerChain.contains("reject")
        return when (filterMode) {
            FilterMode.ALL, FilterMode.FAILED -> true
            FilterMode.TCP -> network == "tcp"
            FilterMode.UDP -> network == "udp"
            FilterMode.DIRECT -> direct
            FilterMode.PROXY -> !direct && !rejected && (c.chains.isNotEmpty() || c.providerChains.isNotEmpty())
            FilterMode.REJECT -> rejected
        }
    }

    private fun matchesQuery(c: ConnectionTracker, q: String): Boolean {
        if (c.id.lowercase().contains(q)) return true
        if (c.rule.lowercase().contains(q)) return true
        if (c.rulePayload.lowercase().contains(q)) return true
        if (c.chains.any { it.lowercase().contains(q) }) return true
        if (c.providerChains.any { it.lowercase().contains(q) }) return true
        val m = c.metadata ?: return false
        return sequenceOf(
            m.host,
            m.process,
            m.processPath,
            m.network,
            m.sniffHost,
            m.destinationIP,
            m.sourceIP,
            m.inboundName,
            m.remoteDestination,
        ).any { it.lowercase().contains(q) }
    }

    fun request(request: Request) {
        requests.trySend(request)
    }
}

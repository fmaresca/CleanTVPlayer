package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.frank.cleantvplayer.data.ChannelIdentityMapper
import com.frank.cleantvplayer.data.IptvOrgMetadataEnricher

/**
 * Shared "Fix Channel Match / Logo" dialog for TV Guide, Phone Guide, and Favorites long-press.
 * Supports candidate search with TH/US tiebreak, Never Auto-Match toggle, and Reset / Clear Override.
 */
object ChannelMatchDialogHelper {

    fun show(
        context: Context,
        channelName: String,
        onUpdated: () -> Unit = {}
    ) {
        val existing = ChannelIdentityMapper.getRecord(context, channelName)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad / 2)
        }

        val statusTv = TextView(context).apply {
            text = when {
                existing?.neverMatch == true -> "Current: Never Auto-Match"
                existing?.manualOverride == true && !existing.canonicalId.isNullOrBlank() ->
                    "Current: Manual → ${existing.alias.ifBlank { existing.canonicalId }}"
                existing?.canonicalId != null ->
                    "Current: Auto (${existing.source}) → ${existing.alias.ifBlank { existing.canonicalId }}"
                else -> "Current: Unmatched (provider logo only)"
            }
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }
        container.addView(statusTv)

        val searchInput = EditText(context).apply {
            hint = "Search channel name (TH/US prioritized)…"
            setText(ChannelIdentityMapper.normalizeName(channelName))
            isSingleLine = true
        }
        container.addView(searchInput)

        val listView = ListView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (220 * context.resources.displayMetrics.density).toInt()
            )
        }
        container.addView(listView)

        var currentMatches = IptvOrgMetadataEnricher.searchCandidates(searchInput.text.toString())
        val listAdapter = ArrayAdapter(
            context,
            android.R.layout.simple_list_item_1,
            currentMatches.map { formatCandidate(it) }.toMutableList()
        )
        listView.adapter = listAdapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                currentMatches = IptvOrgMetadataEnricher.searchCandidates(s?.toString().orEmpty())
                listAdapter.clear()
                listAdapter.addAll(currentMatches.map { formatCandidate(it) })
                listAdapter.notifyDataSetChanged()
            }
        })

        val dialog = AlertDialog.Builder(context)
            .setTitle("Fix Channel Match / Logo")
            .setView(container)
            .setPositiveButton("Never Auto-Match") { _, _ ->
                ChannelIdentityMapper.markNeverMatch(context, channelName)
                Toast.makeText(context, "Marked never auto-match: $channelName", Toast.LENGTH_SHORT).show()
                onUpdated()
            }
            .setNeutralButton("Reset / Clear") { _, _ ->
                ChannelIdentityMapper.clearOverride(context, channelName)
                Toast.makeText(context, "Cleared match override: $channelName", Toast.LENGTH_SHORT).show()
                onUpdated()
            }
            .setNegativeButton("Cancel", null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            val picked = currentMatches.getOrNull(position) ?: return@setOnItemClickListener
            ChannelIdentityMapper.setManualMapping(
                context = context,
                providerName = channelName,
                canonicalId = picked.id,
                alias = picked.name
            )
            Toast.makeText(context, "Mapped to ${picked.name}", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
            onUpdated()
        }

        dialog.show()
    }

    private fun formatCandidate(c: ChannelIdentityMapper.MatchCandidate): String {
        val cc = c.country.uppercase().takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
        return "${c.name}$cc"
    }
}

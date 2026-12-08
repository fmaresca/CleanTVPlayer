package com.frank.cleantvplayer.ui

import android.app.Dialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.MediaApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MultiViewPickerItem(
    val title: String,
    val streamUrl: String?,
    val streamId: Int,
    val isImported: Boolean,
    val logoUrl: String?,
    val epgNow: String?,
    val userAgent: String? = null,
    val httpReferrer: String? = null
)

class MultiViewChannelPicker(
    private val context: Context,
    private val scope: CoroutineScope,
    private val excludeStreamId: Int,
    private val excludeStreamUrl: String?,
    private val onChannelSelected: (MultiViewPickerItem) -> Unit
) {
    private var dialog: Dialog? = null
    private val allItems = mutableListOf<MultiViewPickerItem>()
    private val filteredItems = mutableListOf<MultiViewPickerItem>()
    private lateinit var adapter: PickerAdapter

    fun show() {
        val d = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog = d
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_channel_picker, null)
        d.setContentView(view)

        val rv = view.findViewById<RecyclerView>(R.id.rvPickerChannels)
        val etSearch = view.findViewById<EditText>(R.id.etChannelSearch)
        val pbLoading = view.findViewById<ProgressBar>(R.id.pbPickerLoading)
        val tvEmpty = view.findViewById<TextView>(R.id.tvPickerEmpty)
        val btnCancel = view.findViewById<View>(R.id.btnPickerCancel)

        btnCancel.setOnClickListener { d.dismiss() }

        rv.layoutManager = LinearLayoutManager(context)
        adapter = PickerAdapter(filteredItems) { item ->
            d.dismiss()
            onChannelSelected(item)
        }
        rv.adapter = adapter

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filter(s?.toString().orEmpty(), tvEmpty)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        pbLoading.visibility = View.VISIBLE
        scope.launch(Dispatchers.IO) {
            val items = mutableListOf<MultiViewPickerItem>()
            try {
                val token = AuthRepository(context).token
                if (token.isNotBlank()) {
                    val channels = MediaApiClient.getInstance(context).getLiveChannels(token)
                    for (ch in channels) {
                        if (ch.streamId != excludeStreamId) {
                            val now = ch.programs.firstOrNull()?.title
                            items.add(
                                MultiViewPickerItem(
                                    title = ch.name,
                                    streamUrl = ch.streamUrl,
                                    streamId = ch.streamId,
                                    isImported = false,
                                    logoUrl = ch.logoUrl,
                                    epgNow = now
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {}

            try {
                val imported = ImportedChannelRepository.getInstance(context).getChannels()
                for (imp in imported) {
                    if (imp.streamUrl != excludeStreamUrl) {
                        items.add(
                            MultiViewPickerItem(
                                title = imp.name,
                                streamUrl = imp.streamUrl,
                                streamId = -1,
                                isImported = true,
                                logoUrl = imp.logoUrl,
                                epgNow = imp.groupTitle.takeIf { !it.isNullOrBlank() } ?: "Imported",
                                userAgent = imp.userAgent,
                                httpReferrer = imp.httpReferrer
                            )
                        )
                    }
                }
            } catch (_: Exception) {}

            withContext(Dispatchers.Main) {
                pbLoading.visibility = View.GONE
                allItems.clear()
                allItems.addAll(items)
                filter(etSearch.text?.toString().orEmpty(), tvEmpty)
                if (filteredItems.isNotEmpty()) {
                    rv.requestFocus()
                }
            }
        }

        d.show()
    }

    private fun filter(query: String, tvEmpty: TextView) {
        val q = query.trim().lowercase()
        filteredItems.clear()
        if (q.isEmpty()) {
            filteredItems.addAll(allItems)
        } else {
            for (item in allItems) {
                if (item.title.lowercase().contains(q) || (item.epgNow?.lowercase()?.contains(q) == true)) {
                    filteredItems.add(item)
                }
            }
        }
        adapter.notifyDataSetChanged()
        tvEmpty.visibility = if (filteredItems.isEmpty()) View.VISIBLE else View.GONE
    }

    private class PickerAdapter(
        private val list: List<MultiViewPickerItem>,
        private val onClick: (MultiViewPickerItem) -> Unit
    ) : RecyclerView.Adapter<PickerAdapter.ViewHolder>() {

        class ViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            val ivLogo: ImageView = v.findViewById(R.id.ivItemLogo)
            val tvTitle: TextView = v.findViewById(R.id.tvItemTitle)
            val tvEpg: TextView = v.findViewById(R.id.tvItemEpg)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_channel_picker, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = list[position]
            holder.tvTitle.text = item.title
            holder.tvEpg.text = item.epgNow ?: if (item.isImported) "Imported Channel" else "Live TV"
            if (!item.logoUrl.isNullOrBlank()) {
                Glide.with(holder.itemView.context)
                    .load(item.logoUrl)
                    .placeholder(R.drawable.ic_launcher)
                    .error(R.drawable.ic_launcher)
                    .into(holder.ivLogo)
            } else {
                holder.ivLogo.setImageResource(R.drawable.ic_launcher)
            }
            holder.itemView.setOnClickListener {
                onClick(item)
            }
        }

        override fun getItemCount(): Int = list.size
    }
}

package com.frank.cleantvplayer.data

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.widget.Toast
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

data class CustomChannelGroup(
    val id: String,
    val name: String,
    val channelKeys: List<String> = emptyList(),
    val sortOrder: Int = 0
)

/**
 * Local user-created custom channel collections persisted in app-private storage
 * (`filesDir/custom_channel_groups.json`) with AtomicFile writes, corrupt-file
 * quarantine, single-lock read-modify-write, case-insensitive unique names, and
 * full CRUD / reorder / channel-assignment support.
 */
object CustomChannelGroupsStore {
    private const val FILE_NAME = "custom_channel_groups.json"
    const val GROUP_ID_PREFIX = "custom_group:"
    private val gson = Gson()
    private val storeLock = Any()
    private var cachedGroups: List<CustomChannelGroup>? = null
    private val writeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DaoTV-CustomGroups").apply { isDaemon = true }
    }

    internal fun resetCacheForTests() {
        synchronized(storeLock) { cachedGroups = null }
    }

    private fun storeFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun channelKeyFor(streamId: Int, streamUrl: String?): String =
        if (streamId > 0) streamId.toString()
        else ImportedChannel.generateId(streamUrl.orEmpty())

    fun loadGroups(context: Context): List<CustomChannelGroup> = synchronized(storeLock) {
        cachedGroups ?: loadGroupsFromFile(storeFile(context)).also { cachedGroups = it }
    }

    private fun loadLocked(context: Context): List<CustomChannelGroup> =
        cachedGroups ?: loadGroupsFromFile(storeFile(context)).also { cachedGroups = it }

    internal fun loadGroupsFromFile(file: File): List<CustomChannelGroup> {
        if (!file.exists()) return emptyList()
        val result = AtomicFileHelper.readJsonListWithRecovery(
            file = file,
            gson = gson,
            clazz = CustomChannelGroup::class.java
        )
        return result.items.sortedWith(
            compareBy<CustomChannelGroup> { it.sortOrder }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
    }

    internal fun saveGroupsToFile(file: File, groups: List<CustomChannelGroup>) {
        val normalized = groups.mapIndexed { idx, g -> g.copy(sortOrder = idx) }
        runCatching {
            AtomicFileHelper.writeTextAtomic(file, gson.toJson(normalized))
        }
    }

    private fun saveGroups(context: Context, groups: List<CustomChannelGroup>, async: Boolean = false) {
        val normalized = groups.mapIndexed { idx, g -> g.copy(sortOrder = idx) }
        cachedGroups = normalized
        val file = storeFile(context)
        val json = gson.toJson(normalized)
        if (async) {
            writeExecutor.execute {
                synchronized(storeLock) {
                    runCatching { AtomicFileHelper.writeTextAtomic(file, json) }
                }
            }
        } else {
            runCatching { AtomicFileHelper.writeTextAtomic(file, json) }
        }
    }

    /** Test/debug helper to wait for pending async writes to flush. */
    internal fun flushAsyncWritesForTests() {
        writeExecutor.submit {}.get()
    }

    fun hasDuplicateName(groups: List<CustomChannelGroup>, candidate: String, excludeId: String? = null): Boolean {
        val clean = candidate.trim()
        if (clean.isEmpty()) return false
        return groups.any { it.id != excludeId && it.name.trim().equals(clean, ignoreCase = true) }
    }

    fun createGroup(context: Context, rawName: String, async: Boolean = false): CustomChannelGroup? =
        synchronized(storeLock) {
            val name = rawName.trim().take(60)
            if (name.isEmpty()) return@synchronized null
            val current = loadLocked(context).toMutableList()
            if (hasDuplicateName(current, name)) return@synchronized null
            val group = CustomChannelGroup(
                id = UUID.randomUUID().toString(),
                name = name,
                channelKeys = emptyList(),
                sortOrder = current.size
            )
            current.add(group)
            saveGroups(context, current, async = async)
            group
        }

    fun renameGroup(context: Context, groupId: String, newName: String, async: Boolean = false): Boolean =
        synchronized(storeLock) {
            val clean = newName.trim().take(60)
            if (clean.isEmpty()) return@synchronized false
            val current = loadLocked(context).toMutableList()
            val idx = current.indexOfFirst { it.id == groupId }
            if (idx < 0) return@synchronized false
            if (hasDuplicateName(current, clean, excludeId = groupId)) return@synchronized false
            current[idx] = current[idx].copy(name = clean)
            saveGroups(context, current, async = async)
            true
        }

    fun deleteGroup(context: Context, groupId: String, async: Boolean = false): Boolean =
        synchronized(storeLock) {
            val current = loadLocked(context).toMutableList()
            val removed = current.removeAll { it.id == groupId }
            if (removed) saveGroups(context, current, async = async)
            removed
        }

    fun addChannelToGroup(
        context: Context,
        groupId: String,
        channelKey: String,
        async: Boolean = false
    ): Boolean = synchronized(storeLock) {
        val clean = channelKey.trim()
        if (clean.isEmpty()) return@synchronized false
        val current = loadLocked(context).toMutableList()
        val idx = current.indexOfFirst { it.id == groupId }
        if (idx < 0) return@synchronized false
        val existing = current[idx].channelKeys
        if (clean in existing) return@synchronized true
        current[idx] = current[idx].copy(channelKeys = existing + clean)
        saveGroups(context, current, async = async)
        true
    }

    fun removeChannelFromGroup(
        context: Context,
        groupId: String,
        channelKey: String,
        async: Boolean = false
    ): Boolean = synchronized(storeLock) {
        val current = loadLocked(context).toMutableList()
        val idx = current.indexOfFirst { it.id == groupId }
        if (idx < 0) return@synchronized false
        val updated = current[idx].channelKeys.filter { it != channelKey }
        if (updated.size == current[idx].channelKeys.size) return@synchronized false
        current[idx] = current[idx].copy(channelKeys = updated)
        saveGroups(context, current, async = async)
        true
    }

    fun moveGroupUp(context: Context, groupId: String, async: Boolean = false): Boolean =
        synchronized(storeLock) {
            val reordered = reorderGroups(loadLocked(context), groupId, -1) ?: return@synchronized false
            saveGroups(context, reordered, async = async)
            true
        }

    fun moveGroupDown(context: Context, groupId: String, async: Boolean = false): Boolean =
        synchronized(storeLock) {
            val reordered = reorderGroups(loadLocked(context), groupId, +1) ?: return@synchronized false
            saveGroups(context, reordered, async = async)
            true
        }

    internal fun reorderGroups(
        groups: List<CustomChannelGroup>,
        groupId: String,
        delta: Int
    ): List<CustomChannelGroup>? {
        val list = groups.toMutableList()
        val idx = list.indexOfFirst { it.id == groupId }
        val target = idx + delta
        if (idx < 0 || target !in list.indices) return null
        val tmp = list[idx]
        list[idx] = list[target]
        list[target] = tmp
        return list.mapIndexed { i, g -> g.copy(sortOrder = i) }
    }

    /**
     * Resolves non-empty custom groups in saved `sortOrder` into [EpgGroup] lists,
     * safely skipping empty groups and stale/deleted channel keys.
     */
    fun toEpgGroups(context: Context, allChannels: List<Channel>): List<EpgGroup> {
        val groups = loadGroups(context)
        if (groups.isEmpty() || allChannels.isEmpty()) return emptyList()
        val byKey = HashMap<String, Channel>(allChannels.size * 2)
        for (ch in allChannels) {
            byKey[channelKeyFor(ch.streamId, ch.streamUrl)] = ch
            if (ch.streamId > 0) byKey[ch.streamId.toString()] = ch
        }
        return groups.mapNotNull { g ->
            val members = g.channelKeys.mapNotNull { byKey[it] }.distinctBy { it.id }
            if (members.isEmpty()) null else EpgGroup(title = "★ ${g.name}", channels = members)
        }
    }

    /**
     * D-pad + Touch multi-select dialog to assign/unassign a channel across custom groups,
     * with an inline "+ New Group" option. Disk writes are dispatched off the UI thread.
     */
    fun showAssignChannelDialog(
        activity: Activity,
        channelTitle: String,
        streamId: Int,
        streamUrl: String?,
        onChanged: (() -> Unit)? = null
    ) {
        val channelKey = channelKeyFor(streamId, streamUrl)
        val groups = loadGroups(activity)
        val labels = groups.map { it.name }.toTypedArray()
        val checked = BooleanArray(groups.size) { i -> channelKey in groups[i].channelKeys }

        AlertDialog.Builder(activity)
            .setTitle("Groups: $channelTitle")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val g = groups.getOrNull(which) ?: return@setMultiChoiceItems
                if (isChecked) {
                    addChannelToGroup(activity, g.id, channelKey, async = true)
                } else {
                    removeChannelFromGroup(activity, g.id, channelKey, async = true)
                }
                onChanged?.invoke()
            }
            .setNeutralButton("+ New Group") { _, _ ->
                val et = EditText(activity).apply { hint = "Group name (e.g. News, Local)" }
                AlertDialog.Builder(activity)
                    .setTitle("Create Custom Group")
                    .setView(et)
                    .setPositiveButton("Create & Add") { _, _ ->
                        val created = createGroup(activity, et.text.toString(), async = true)
                        if (created != null) {
                            addChannelToGroup(activity, created.id, channelKey, async = true)
                            Toast.makeText(activity, "Added to \"${created.name}\"", Toast.LENGTH_SHORT).show()
                            onChanged?.invoke()
                        } else {
                            Toast.makeText(activity, "Name empty or already exists", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setPositiveButton("Done") { _, _ ->
                if (groups.isEmpty()) {
                    Toast.makeText(activity, "Tap + New Group to create one", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    fun showManagerDialog(activity: Activity) {
        val groups = loadGroups(activity)
        val items = mutableListOf("+ Create New Group")
        for (g in groups) {
            items.add("${g.name} (${g.channelKeys.size} channel${if (g.channelKeys.size == 1) "" else "s"})")
        }
        AlertDialog.Builder(activity)
            .setTitle("Custom Channel Groups")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    val et = EditText(activity).apply { hint = "Group name (e.g. News, Kids, Local)" }
                    AlertDialog.Builder(activity)
                        .setTitle("Create Custom Group")
                        .setView(et)
                        .setPositiveButton("Create") { _, _ ->
                            val created = createGroup(activity, et.text.toString(), async = true)
                            if (created != null) {
                                Toast.makeText(activity, "Created \"${created.name}\"", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(activity, "Name empty or already exists", Toast.LENGTH_SHORT).show()
                            }
                            showManagerDialog(activity)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    val g = groups.getOrNull(which - 1) ?: return@setItems
                    showGroupActionsDialog(activity, g)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showGroupActionsDialog(activity: Activity, group: CustomChannelGroup) {
        val actions = arrayOf("Rename Group", "Move Up", "Move Down", "Delete Group")
        AlertDialog.Builder(activity)
            .setTitle(group.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        val et = EditText(activity).apply { setText(group.name) }
                        AlertDialog.Builder(activity)
                            .setTitle("Rename Group")
                            .setView(et)
                            .setPositiveButton("Save") { _, _ ->
                                val ok = renameGroup(activity, group.id, et.text.toString(), async = false)
                                if (!ok) {
                                    Toast.makeText(activity, "Name empty or already exists", Toast.LENGTH_SHORT).show()
                                }
                                showManagerDialog(activity)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    1 -> {
                        moveGroupUp(activity, group.id, async = false)
                        showManagerDialog(activity)
                    }
                    2 -> {
                        moveGroupDown(activity, group.id, async = false)
                        showManagerDialog(activity)
                    }
                    3 -> {
                        AlertDialog.Builder(activity)
                            .setTitle("Delete \"${group.name}\"?")
                            .setPositiveButton("Delete") { _, _ ->
                                deleteGroup(activity, group.id, async = false)
                                showManagerDialog(activity)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Back") { _, _ -> showManagerDialog(activity) }
            .show()
    }
}

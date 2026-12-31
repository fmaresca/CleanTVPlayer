package com.frank.cleantvplayer.data

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.widget.Toast
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

data class CustomChannelGroup(
    val id: String,
    val name: String,
    val channelKeys: List<String> = emptyList(),
    val sortOrder: Int = 0
)

/**
 * Local user-created custom channel collections persisted in app-private storage
 * (`filesDir/custom_channel_groups.json`) with full CRUD and reorder support.
 */
object CustomChannelGroupsStore {
    private const val FILE_NAME = "custom_channel_groups.json"
    private val gson = Gson()
    private val listType = object : TypeToken<List<CustomChannelGroup>>() {}.type

    private fun storeFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    fun loadGroups(context: Context): List<CustomChannelGroup> {
        val f = storeFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            val raw = f.readText(Charsets.UTF_8)
            (gson.fromJson<List<CustomChannelGroup>>(raw, listType) ?: emptyList())
                .sortedWith(compareBy<CustomChannelGroup> { it.sortOrder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun saveGroups(context: Context, groups: List<CustomChannelGroup>) {
        val normalized = groups.mapIndexed { idx, g -> g.copy(sortOrder = idx) }
        val f = storeFile(context)
        val tmp = File(f.parentFile, "$FILE_NAME.tmp")
        runCatching {
            tmp.writeText(gson.toJson(normalized), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(gson.toJson(normalized), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun createGroup(context: Context, rawName: String): CustomChannelGroup? {
        val name = rawName.trim()
        if (name.isEmpty()) return null
        val current = loadGroups(context).toMutableList()
        val group = CustomChannelGroup(
            id = UUID.randomUUID().toString(),
            name = name.take(60),
            channelKeys = emptyList(),
            sortOrder = current.size
        )
        current.add(group)
        saveGroups(context, current)
        return group
    }

    fun renameGroup(context: Context, groupId: String, newName: String): Boolean {
        val clean = newName.trim().take(60)
        if (clean.isEmpty()) return false
        val current = loadGroups(context).toMutableList()
        val idx = current.indexOfFirst { it.id == groupId }
        if (idx < 0) return false
        current[idx] = current[idx].copy(name = clean)
        saveGroups(context, current)
        return true
    }

    fun deleteGroup(context: Context, groupId: String): Boolean {
        val current = loadGroups(context).toMutableList()
        val removed = current.removeAll { it.id == groupId }
        if (removed) saveGroups(context, current)
        return removed
    }

    fun addChannelToGroup(context: Context, groupId: String, channelKey: String): Boolean {
        val clean = channelKey.trim()
        if (clean.isEmpty()) return false
        val current = loadGroups(context).toMutableList()
        val idx = current.indexOfFirst { it.id == groupId }
        if (idx < 0) return false
        val existing = current[idx].channelKeys
        if (clean in existing) return true
        current[idx] = current[idx].copy(channelKeys = existing + clean)
        saveGroups(context, current)
        return true
    }

    fun removeChannelFromGroup(context: Context, groupId: String, channelKey: String): Boolean {
        val current = loadGroups(context).toMutableList()
        val idx = current.indexOfFirst { it.id == groupId }
        if (idx < 0) return false
        val updated = current[idx].channelKeys.filter { it != channelKey }
        if (updated.size == current[idx].channelKeys.size) return false
        current[idx] = current[idx].copy(channelKeys = updated)
        saveGroups(context, current)
        return true
    }

    fun moveGroupUp(context: Context, groupId: String): Boolean {
        val reordered = reorderGroups(loadGroups(context), groupId, -1) ?: return false
        saveGroups(context, reordered)
        return true
    }

    fun moveGroupDown(context: Context, groupId: String): Boolean {
        val reordered = reorderGroups(loadGroups(context), groupId, +1) ?: return false
        saveGroups(context, reordered)
        return true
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
                            val created = createGroup(activity, et.text.toString())
                            if (created != null) {
                                Toast.makeText(activity, "Created \"${created.name}\"", Toast.LENGTH_SHORT).show()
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
                                renameGroup(activity, group.id, et.text.toString())
                                showManagerDialog(activity)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    1 -> {
                        moveGroupUp(activity, group.id)
                        showManagerDialog(activity)
                    }
                    2 -> {
                        moveGroupDown(activity, group.id)
                        showManagerDialog(activity)
                    }
                    3 -> {
                        AlertDialog.Builder(activity)
                            .setTitle("Delete \"${group.name}\"?")
                            .setPositiveButton("Delete") { _, _ ->
                                deleteGroup(activity, group.id)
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

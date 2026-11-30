package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

data class ReminderItem(
    val id: String,
    val channelId: String,
    val channelName: String,
    val programTitle: String,
    val startEpochMs: Long,
    val endEpochMs: Long = 0L,
    val description: String? = null,
    val createdMs: Long = System.currentTimeMillis(),
    var notified: Boolean = false
)

class ReminderRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "reminders.json")
    private val gson = Gson()
    private val remindersMap = LinkedHashMap<String, ReminderItem>()

    init {
        loadFromFile()
    }

    @Synchronized
    private fun loadFromFile() {
        if (!file.exists()) return
        try {
            val json = file.readText()
            val listType = object : TypeToken<List<ReminderItem>>() {}.type
            val list: List<ReminderItem>? = gson.fromJson(json, listType)
            remindersMap.clear()
            list?.forEach { remindersMap[it.id] = it }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    private fun persistToFile() {
        try {
            val list = remindersMap.values.toList()
            val json = gson.toJson(list)
            file.writeText(json)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun addReminder(item: ReminderItem) {
        remindersMap[item.id] = item
        persistToFile()
    }

    @Synchronized
    fun removeReminder(id: String) {
        if (remindersMap.remove(id) != null) {
            persistToFile()
        }
    }

    @Synchronized
    fun isReminderSet(id: String): Boolean {
        return remindersMap.containsKey(id)
    }

    @Synchronized
    fun isReminderSet(channelId: String, startEpochMs: Long): Boolean {
        val id = "${channelId}_$startEpochMs"
        return remindersMap.containsKey(id)
    }

    @Synchronized
    fun getAllReminders(): List<ReminderItem> {
        return remindersMap.values.toList().sortedBy { it.startEpochMs }
    }

    @Synchronized
    fun getDueReminders(currentEpochMs: Long = System.currentTimeMillis()): List<ReminderItem> {
        val windowBefore = 60_000L // 1 minute before start
        val windowAfter = 180_000L // 3 minutes after start
        val due = remindersMap.values.filter {
            !it.notified && currentEpochMs in (it.startEpochMs - windowBefore)..(it.startEpochMs + windowAfter)
        }
        due.forEach {
            it.notified = true
        }
        if (due.isNotEmpty()) {
            persistToFile()
        }
        return due
    }

    @Synchronized
    fun cleanExpiredReminders(currentEpochMs: Long = System.currentTimeMillis()) {
        val cutoff = currentEpochMs - (6 * 3600 * 1000L) // 6 hours old
        val beforeSize = remindersMap.size
        remindersMap.values.removeAll { it.startEpochMs < cutoff }
        if (remindersMap.size != beforeSize) {
            persistToFile()
        }
    }

    companion object {
        @Volatile
        private var instance: ReminderRepository? = null

        fun getInstance(context: Context): ReminderRepository {
            return instance ?: synchronized(this) {
                instance ?: ReminderRepository(context).also { instance = it }
            }
        }
    }
}

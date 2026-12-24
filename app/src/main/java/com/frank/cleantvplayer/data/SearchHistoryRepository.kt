package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

class SearchHistoryRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "search_history.json")
    private val gson = Gson()
    private val historyList = mutableListOf<String>()

    @Volatile private var quarantined = false

    init {
        loadFromFile()
    }

    @Synchronized
    private fun loadFromFile() {
        val result = com.frank.cleantvplayer.util.AtomicFileHelper.readJsonListWithRecovery(
            file,
            gson,
            String::class.java
        )
        quarantined = result.quarantined && result.quarantinedFile == null
        if (!result.quarantined) {
            historyList.clear()
            historyList.addAll(result.items)
        }
    }

    @Synchronized
    private fun persistToFile() {
        if (quarantined) return
        try {
            val json = gson.toJson(historyList)
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(file, json)
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    @Synchronized
    internal fun replaceAllSearches(searches: List<String>) {
        quarantined = false
        historyList.clear()
        searches.filter { it.isNotBlank() }.take(10).forEach { historyList.add(it) }
        persistToFile()
    }

    @Synchronized
    fun getRecentSearches(): List<String> {
        return historyList.toList()
    }

    @Synchronized
    fun getRecentSearches(scope: String): List<String> {
        if (scope == "global" || scope.isBlank()) return getRecentSearches()
        return loadScopedList(scope)
    }

    @Synchronized
    fun addSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        historyList.remove(trimmed)
        historyList.add(0, trimmed)
        while (historyList.size > 10) {
            historyList.removeAt(historyList.size - 1)
        }
        persistToFile()
    }

    @Synchronized
    fun addSearch(query: String, scope: String) {
        if (scope == "global" || scope.isBlank()) {
            addSearch(query)
            return
        }
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        val list = loadScopedList(scope).toMutableList()
        list.remove(trimmed)
        list.add(0, trimmed)
        while (list.size > 10) {
            list.removeAt(list.size - 1)
        }
        saveScopedList(scope, list)
    }

    @Synchronized
    fun clearAll() {
        historyList.clear()
        persistToFile()
    }

    @Synchronized
    fun clearAll(scope: String) {
        if (scope == "global" || scope.isBlank()) {
            clearAll()
            return
        }
        saveScopedList(scope, emptyList())
    }

    private fun scopedFile(scope: String): File {
        val safe = scope.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifBlank { "default" }
        return File(appContext.filesDir, "search_history_${safe}.json")
    }

    private fun loadScopedList(scope: String): List<String> {
        val f = scopedFile(scope)
        if (!f.exists()) return emptyList()
        val result = com.frank.cleantvplayer.util.AtomicFileHelper.readJsonListWithRecovery(
            f,
            gson,
            String::class.java
        )
        return if (!result.quarantined) result.items else emptyList()
    }

    private fun saveScopedList(scope: String, list: List<String>) {
        try {
            val json = gson.toJson(list)
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(scopedFile(scope), json)
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    companion object {
        @Volatile
        private var instance: SearchHistoryRepository? = null

        fun getInstance(context: Context): SearchHistoryRepository {
            return instance ?: synchronized(this) {
                instance ?: SearchHistoryRepository(context).also { instance = it }
            }
        }
    }
}

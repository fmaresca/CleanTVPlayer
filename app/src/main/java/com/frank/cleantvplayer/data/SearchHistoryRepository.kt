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

    init {
        loadFromFile()
    }

    @Synchronized
    private fun loadFromFile() {
        if (!file.exists()) return
        try {
            val json = file.readText()
            val listType = object : TypeToken<List<String>>() {}.type
            val list: List<String>? = gson.fromJson(json, listType)
            historyList.clear()
            if (list != null) {
                historyList.addAll(list)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    private fun persistToFile() {
        try {
            val json = gson.toJson(historyList)
            file.writeText(json)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun getRecentSearches(): List<String> {
        return historyList.toList()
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
    fun removeSearch(query: String) {
        if (historyList.remove(query)) {
            persistToFile()
        }
    }

    @Synchronized
    fun clearAll() {
        historyList.clear()
        persistToFile()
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

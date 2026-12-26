package com.packagedock.app.data.settings

import android.content.Context
import org.json.JSONArray

object SearchHistoryPolicy {
    const val DEFAULT_LIMIT = 10

    fun add(existing: List<String>, query: String, limit: Int = DEFAULT_LIMIT): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return existing
        val next = buildList {
            add(trimmed)
            existing.forEach { item ->
                if (!item.equals(trimmed, ignoreCase = true)) add(item)
            }
        }
        return next.take(limit.coerceAtLeast(1))
    }
}

class SearchHistoryStore(
    context: Context,
    private val limit: Int = SearchHistoryPolicy.DEFAULT_LIMIT,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<String> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.optString(index).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }.take(limit)
        }.getOrDefault(emptyList())
    }

    fun add(query: String): List<String> {
        val updated = SearchHistoryPolicy.add(load(), query, limit)
        save(updated)
        return updated
    }

    fun clear(): List<String> {
        prefs.edit().remove(KEY_ITEMS).apply()
        return emptyList()
    }

    private fun save(items: List<String>) {
        val array = JSONArray()
        items.forEach(array::put)
        prefs.edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    private companion object {
        const val PREFS_NAME = "search_history"
        const val KEY_ITEMS = "queries"
    }
}
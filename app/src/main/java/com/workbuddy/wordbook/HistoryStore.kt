package com.workbuddy.wordbook

import android.content.Context
import org.json.JSONArray

/** 查词历史记录，存 SharedPreferences，最多保留 12 条 */
object HistoryStore {

    private const val PREFS = "search_history"
    private const val KEY = "words"
    private const val MAX = 12

    fun load(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return try {
            val arr = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun push(context: Context, word: String) {
        val list = load(context).toMutableList()
        list.removeAll { it.equals(word, ignoreCase = true) }
        list.add(0, word)
        while (list.size > MAX) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }
}

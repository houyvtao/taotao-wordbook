package com.workbuddy.wordbook

import android.content.Context

/** 背单词相关的偏好设置（显词模式等） */
object StudyPref {

    private const val PREF = "wordbook_settings"
    private const val KEY_WORD_MODE = "study_word_mode"

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 显词模式：点单词卡片翻成中文，2 秒后自动翻回英文 */
    fun isWordMode(c: Context): Boolean = prefs(c).getBoolean(KEY_WORD_MODE, false)

    fun setWordMode(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY_WORD_MODE, on).apply()
    }
}

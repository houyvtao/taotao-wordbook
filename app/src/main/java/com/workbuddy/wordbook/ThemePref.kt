package com.workbuddy.wordbook

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

/**
 * 外观（暗色模式）设置。
 *
 * 三态：跟随系统 / 强制浅色 / 强制深色。
 * 之所以不只用「跟随系统」，是因为部分国产 ROM 不会把系统的深色状态
 * 传给应用（只做强制反色渲染），导致晚上依然是白屏。给出显式开关后
 * 用户总能手动切到深色。
 */
object ThemePref {

    private const val PREF = "wordbook_settings"
    private const val KEY_FOLLOW = "appearance_follow_system"
    private const val KEY_DARK = "appearance_dark"

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isFollowSystem(c: Context): Boolean = prefs(c).getBoolean(KEY_FOLLOW, true)

    fun isDark(c: Context): Boolean = prefs(c).getBoolean(KEY_DARK, false)

    /** 当前系统本身是否处于深色 */
    fun isSystemDark(c: Context): Boolean =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    fun setFollowSystem(c: Context, follow: Boolean) {
        prefs(c).edit().putBoolean(KEY_FOLLOW, follow).apply()
        apply(c)
    }

    fun setDark(c: Context, dark: Boolean) {
        prefs(c).edit().putBoolean(KEY_DARK, dark).apply()
        apply(c)
    }

    /** 启动时 / 修改设置后应用一次 */
    fun apply(c: Context) {
        val mode = when {
            isFollowSystem(c) -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            isDark(c) -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_NO
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    /** 判断当前界面实际是不是深色（给状态栏图标配色用） */
    fun isNightNow(c: Context): Boolean =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
}

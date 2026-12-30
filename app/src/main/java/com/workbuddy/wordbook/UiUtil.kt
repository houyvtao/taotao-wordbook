package com.workbuddy.wordbook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding

/** 界面小工具：处理安卓 15 强制全面屏导致的状态栏遮挡，以及状态栏图标明暗 */
object UiUtil {

    private fun activityOf(view: View): Activity? {
        var c: Context? = view.context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    /**
     * 给根布局加上状态栏高度的顶部留白，并让状态栏图标颜色跟随深浅色
     * （浅色界面用深色图标，深色界面用浅色图标，否则会看不见）
     */
    fun applyStatusBarInset(view: View) {
        activityOf(view)?.let { activity ->
            val night = ThemePref.isNightNow(activity)
            WindowInsetsControllerCompat(
                activity.window,
                activity.window.decorView
            ).isAppearanceLightStatusBars = !night
        }

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(top = bars.top)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }

    /** 底部导航（首页 / 我的）选中态着色：选中项用主题色，另一个用灰色 */
    fun tintBottomNav(activity: Activity, homeSelected: Boolean) {
        val primary = activity.getColor(R.color.primary)
        val hint = activity.getColor(R.color.textHint)
        val homeColor = if (homeSelected) primary else hint
        val mineColor = if (homeSelected) hint else primary
        activity.findViewById<ImageView>(R.id.navHomeIcon)?.setColorFilter(homeColor)
        activity.findViewById<TextView>(R.id.navHomeText)?.setTextColor(homeColor)
        activity.findViewById<ImageView>(R.id.navMineIcon)?.setColorFilter(mineColor)
        activity.findViewById<TextView>(R.id.navMineText)?.setTextColor(mineColor)
    }
}

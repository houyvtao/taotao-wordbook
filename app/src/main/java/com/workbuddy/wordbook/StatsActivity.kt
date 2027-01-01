package com.workbuddy.wordbook

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** 「我的」页：学习统计（概览 + 签到日历），底部导航可切回首页 */
class StatsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_stats)
        UiUtil.applyStatusBarInset(findViewById(R.id.rootStats))
        UiUtil.tintBottomNav(this, homeSelected = false)

        findViewById<View>(R.id.navHome).setOnClickListener { finish() }
        findViewById<View>(R.id.navMine).setOnClickListener { /* 已在「我的」 */ }
    }

    /** 切回首页也直接变，不带滑动/渐变动画 */
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    override fun onResume() {
        super.onResume()
        render()
        // 进统计页顺手和电脑端对一次，学习时长和签到日历才是最新的
        SyncManager.syncAsync(this, "auto") { _, _ ->
            if (isFinishing || isDestroyed) return@syncAsync
            render()
        }
    }

    private fun render() {
        findViewById<TextView>(R.id.textTodayWords).text = StatsStore.todayWords(this).toString()
        findViewById<TextView>(R.id.textTotalWords).text = StatsStore.totalWords(this).toString()
        findViewById<TextView>(R.id.textTodayMinutes).text = StatsStore.todayMinutes(this).toString()
        findViewById<TextView>(R.id.textTotalMinutes).text = StatsStore.totalMinutes(this).toString()
        findViewById<TextView>(R.id.textStreak).text = "连续签到 ${StatsStore.streak(this)} 天"
        renderWeek()
    }

    /** 本周 MON~SUN：学过的日子填实心圆，今天高亮显示「今」 */
    private fun renderWeek() {
        val layout = findViewById<LinearLayout>(R.id.layoutWeek)
        layout.removeAllViews()
        val labels = arrayOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
        val week = StatsStore.currentWeek()
        val dp = resources.displayMetrics.density

        for (i in 0 until 7) {
            val time = week[i]
            val today = StatsStore.isToday(time)
            val signed = StatsStore.isSignedOn(this, time)

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val label = TextView(this).apply {
                text = labels[i]
                textSize = 10f
                setTextColor(getColor(if (today) R.color.primary else R.color.textHint))
            }
            col.addView(label)
            val day = TextView(this).apply {
                text = if (today) "今" else StatsStore.dayOfMonth(time).toString()
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(getColor(
                    when {
                        signed -> android.R.color.white
                        today -> R.color.primary
                        else -> R.color.textPrimary
                    }
                ))
                if (signed) setBackgroundResource(R.drawable.bg_circle_primary)
            }
            val lp = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt()).apply {
                topMargin = (6 * dp).toInt()
            }
            col.addView(day, lp)
            layout.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }
}

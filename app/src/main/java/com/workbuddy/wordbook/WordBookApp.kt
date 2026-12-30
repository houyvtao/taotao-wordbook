package com.workbuddy.wordbook

import android.app.Activity
import android.app.Application
import android.os.Bundle

/** 启动即应用已保存的外观设置；同时统计 App 前台停留时间（算学习时长） */
class WordBookApp : Application() {

    private var foreground = 0
    private var resumedAt = 0L

    override fun onCreate() {
        super.onCreate()
        ThemePref.apply(this)
        // 老版本服务商不一致，统一迁到 DeepSeek deepseek-flash
        AiHelper.ensureMigrated(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (foreground == 0) resumedAt = System.currentTimeMillis()
                foreground++
            }

            override fun onActivityStopped(activity: Activity) {
                foreground--
                if (foreground <= 0) {
                    foreground = 0
                    flushStudyTime()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** 把这段前台停留时间累加到当天学习时长 */
    private fun flushStudyTime() {
        if (resumedAt <= 0L) return
        val seconds = (System.currentTimeMillis() - resumedAt) / 1000
        if (seconds > 0) StatsStore.addSeconds(this, seconds)
        resumedAt = 0L
    }
}

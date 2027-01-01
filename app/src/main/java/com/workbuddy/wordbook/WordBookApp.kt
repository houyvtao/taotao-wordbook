package com.workbuddy.wordbook

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/** 启动即应用已保存的外观设置；统计 App 前台停留时间（算学习时长）；前台时定时和电脑端云同步 */
class WordBookApp : Application() {

    private var foreground = 0
    private var resumedAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    /** App 开着的时候每 5 分钟同步一次，不追求实时，连上 WiFi 能同步上就行 */
    private val periodicSync = object : Runnable {
        override fun run() {
            if (foreground > 0) {
                SyncManager.syncAsync(this@WordBookApp, "timer")
                handler.postDelayed(this, SYNC_INTERVAL)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ThemePref.apply(this)
        // 老版本服务商是 DeepSeek / 硅基流动，统一迁到免费的智谱 GLM
        AiHelper.ensureMigrated(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (foreground == 0) {
                    resumedAt = System.currentTimeMillis()
                    // 打开 App / 从后台回来：先同步一轮，再定时同步
                    SyncManager.syncAsync(this@WordBookApp, "auto")
                    handler.removeCallbacks(periodicSync)
                    handler.postDelayed(periodicSync, SYNC_INTERVAL)
                }
                foreground++
            }

            override fun onActivityStopped(activity: Activity) {
                foreground--
                if (foreground <= 0) {
                    foreground = 0
                    handler.removeCallbacks(periodicSync)
                    flushStudyTime()
                    // 刚攒下的学习时长也一起同步上去
                    SyncManager.syncAsync(this@WordBookApp, "change")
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

    companion object {
        private const val SYNC_INTERVAL = 5 * 60 * 1000L
    }
}

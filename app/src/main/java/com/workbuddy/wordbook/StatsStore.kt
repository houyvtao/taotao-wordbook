package com.workbuddy.wordbook

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 学习统计（v3.5）：
 * - 按天记录"学过的词条"集合（同一个词一天只算 1 次）：今日学习&复习、累计学习（历史去重）
 * - 按天累计 App 前台停留秒数：今日总时长、累计时长
 * - 签到日历：当天有学习记录即自动签到；连续签到天数
 * 全部存在 SharedPreferences("wordbook_stats")，key 前缀 w_ / s_ + yyyy-MM-dd。
 */
object StatsStore {

    private const val PREF = "wordbook_stats"

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun keyOf(time: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(time))

    private fun todayKey(): String = keyOf(System.currentTimeMillis())

    /** 记一次学习：查词、进详情、显词模式点开、收藏 都算；同一天同一个词只算一次 */
    fun markStudied(c: Context, word: String) {
        val w = word.trim().lowercase(Locale.US)
        if (w.isEmpty()) return
        val p = prefs(c)
        val key = "w_${todayKey()}"
        val set = HashSet(p.getStringSet(key, emptySet()) ?: emptySet())
        if (set.add(w)) p.edit().putStringSet(key, set).apply()
    }

    fun todayWords(c: Context): Int =
        prefs(c).getStringSet("w_${todayKey()}", emptySet())?.size ?: 0

    /** 历史累计学过的不同词条数（删掉的词也算，保留学习记录） */
    fun totalWords(c: Context): Int {
        val all = HashSet<String>()
        for ((k, v) in prefs(c).all) {
            if (k.startsWith("w_") && v is Set<*>) {
                for (x in v) (x as? String)?.let { all.add(it) }
            }
        }
        return all.size
    }

    /** 累加 App 前台停留时间（秒），记到当天 */
    fun addSeconds(c: Context, seconds: Long) {
        if (seconds <= 0) return
        val p = prefs(c)
        val key = "s_${todayKey()}"
        p.edit().putLong(key, p.getLong(key, 0L) + seconds).apply()
    }

    fun todayMinutes(c: Context): Int =
        (prefs(c).getLong("s_${todayKey()}", 0L) / 60).toInt()

    fun totalMinutes(c: Context): Int {
        var total = 0L
        for ((k, v) in prefs(c).all) {
            if (k.startsWith("s_") && v is Long) total += v
        }
        return (total / 60).toInt()
    }

    fun isSignedOn(c: Context, time: Long): Boolean =
        !prefs(c).getStringSet("w_${keyOf(time)}", emptySet()).isNullOrEmpty()

    /** 连续签到天数：今天没学就从昨天开始往前数；中间断一天就停 */
    fun streak(c: Context): Int {
        val cal = Calendar.getInstance()
        if (!isSignedOn(c, cal.timeInMillis)) cal.add(Calendar.DAY_OF_YEAR, -1)
        var count = 0
        while (isSignedOn(c, cal.timeInMillis)) {
            count++
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return count
    }

    /** 本周周一到周日的时间戳（中午 12 点，避免时区/零点边界问题） */
    fun currentWeek(): List<Long> {
        val cal = Calendar.getInstance()
        val dow = cal.get(Calendar.DAY_OF_WEEK) // SUNDAY=1, MONDAY=2 ... SATURDAY=7
        val offset = if (dow == Calendar.SUNDAY) 6 else dow - Calendar.MONDAY
        cal.add(Calendar.DAY_OF_YEAR, -offset)
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val out = ArrayList<Long>(7)
        for (i in 0 until 7) {
            out.add(cal.timeInMillis)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }

    fun isToday(time: Long): Boolean = keyOf(time) == todayKey()

    fun dayOfMonth(time: Long): Int =
        Calendar.getInstance().apply { timeInMillis = time }.get(Calendar.DAY_OF_MONTH)
}

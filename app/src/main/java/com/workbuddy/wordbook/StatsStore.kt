package com.workbuddy.wordbook

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 云同步用的一天学习记录：学过的词集合 + 每台设备当天停留秒数 */
data class StudyDay(
    val words: Set<String> = emptySet(),
    val secBy: Map<String, Long> = emptyMap()
)

/**
 * 学习统计（v4.0 起支持云同步合并）：
 * - 按天记录"学过的词条"集合（同一个词一天只算 1 次）：今日学习&复习、累计学习（历史去重）
 * - 按天累计 App 前台停留秒数：今日总时长、累计时长
 * - 签到日历：当天有学习记录即自动签到；连续签到天数
 * 存在 SharedPreferences("wordbook_stats")：
 *   w_yyyy-MM-dd  当天学过的词（本地 + 电脑端合并后的并集）
 *   s_yyyy-MM-dd  本机当天停留秒数
 *   r_yyyy-MM-dd  其它设备当天秒数（JSON：{"设备ID": 秒数}，同步时并进来）
 * 设备 ID 存在 SharedPreferences("wordbook_sync") 的 device_id。
 */
object StatsStore {

    private const val PREF = "wordbook_stats"
    private const val SYNC_PREF = "wordbook_sync"

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun syncPrefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(SYNC_PREF, Context.MODE_PRIVATE)

    /** 本机设备 ID：同步合并秒数时用来区分是哪台设备学的 */
    fun deviceId(c: Context): String {
        val p = syncPrefs(c)
        var id = p.getString("device_id", null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString()
            p.edit().putString("device_id", id).apply()
        }
        return id
    }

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

    /** 其它设备某天的秒数表（来自上次同步） */
    private fun remoteSeconds(p: SharedPreferences, date: String): Map<String, Long> {
        val raw = p.getString("r_$date", null)
        if (raw.isNullOrBlank()) return emptyMap()
        val out = HashMap<String, Long>()
        try {
            val o = JSONObject(raw)
            for (k in o.keys()) {
                val v = o.optLong(k, 0L)
                if (v > 0) out[k] = v
            }
        } catch (ignored: Exception) {
        }
        return out
    }

    /** 某天总秒数 = 本机 s_ + 其它设备 r_ */
    private fun daySeconds(p: SharedPreferences, date: String): Long {
        var total = p.getLong("s_$date", 0L)
        for (v in remoteSeconds(p, date).values) total += v
        return total
    }

    fun todayMinutes(c: Context): Int =
        (daySeconds(prefs(c), todayKey()) / 60).toInt()

    fun totalMinutes(c: Context): Int {
        val p = prefs(c)
        val dates = HashSet<String>()
        for (k in p.all.keys) {
            if (k.startsWith("s_") || k.startsWith("r_")) dates.add(k.substring(2))
        }
        var total = 0L
        for (d in dates) total += daySeconds(p, d)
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

    // ===================== 云同步导入导出 =====================

    /** 导出本机全部统计，交给 SyncManager 和云端合并 */
    fun exportDays(c: Context): Map<String, StudyDay> {
        val p = prefs(c)
        val me = deviceId(c)
        val dates = HashSet<String>()
        for (k in p.all.keys) {
            if (k.startsWith("w_") || k.startsWith("s_") || k.startsWith("r_")) dates.add(k.substring(2))
        }
        val out = LinkedHashMap<String, StudyDay>()
        for (d in dates) {
            val words = p.getStringSet("w_$d", emptySet()).orEmpty()
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }
                .toSet()
            val sec = HashMap<String, Long>()
            for ((k, v) in remoteSeconds(p, d)) if (k != me) sec[k] = v
            val own = p.getLong("s_$d", 0L)
            if (own > 0) sec[me] = own
            if (words.isEmpty() && sec.isEmpty()) continue
            out[d] = StudyDay(words, sec)
        }
        return out
    }

    /** 把合并后的统计写回本机：词取并集；本机秒数取大；其它设备秒数存 r_ */
    fun applyMergedDays(c: Context, days: Map<String, StudyDay>) {
        val p = prefs(c)
        val me = deviceId(c)
        val editor = p.edit()
        val dates = HashSet<String>()
        for (k in p.all.keys) {
            if (k.startsWith("w_") || k.startsWith("s_") || k.startsWith("r_")) dates.add(k.substring(2))
        }
        dates.addAll(days.keys)
        for (d in dates) {
            val merged = days[d]
            if (merged == null) {
                // 合并结果里没有这一天，说明本地也是空壳，清掉
                editor.remove("w_$d")
                editor.remove("r_$d")
                continue
            }
            if (merged.words.isEmpty()) editor.remove("w_$d")
            else editor.putStringSet("w_$d", HashSet(merged.words))

            val own = merged.secBy[me] ?: 0L
            if (own > p.getLong("s_$d", 0L)) editor.putLong("s_$d", own)

            val others = JSONObject()
            for ((k, v) in merged.secBy) if (k != me && v > 0) others.put(k, v)
            if (others.length() == 0) editor.remove("r_$d")
            else editor.putString("r_$d", others.toString())
        }
        editor.apply()
    }
}

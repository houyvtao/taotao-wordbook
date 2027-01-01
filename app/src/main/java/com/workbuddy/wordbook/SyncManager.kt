package com.workbuddy.wordbook

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 同步文档里的一个词条（字段名和电脑端 lib/sync.js 完全一致） */
data class SyncWord(
    var word: String = "",
    var phonetic: String = "",
    var meaning: String = "",
    var example: String = "",
    var exampleZh: String = "",
    var synonyms: String = "",
    var forms: String = "",
    var aiNote: String = "",
    var createdAt: Long = 0L,
    var updatedAt: Long = 0L,
    var deleted: Boolean = false,
    var deletedAt: Long = 0L
)

/**
 * 云同步（坚果云 WebDAV 单文件）：
 * 手机和电脑读写同一个文件 taotao-wordbook-sync.json，合并规则和电脑端一致：
 * - 词条按小写单词当 key，updatedAt 大的一方说了算（定生死）
 * - 活词缺字段从另一方补，createdAt 取小，updatedAt 取大；墓碑清空内容
 * - 统计按天合并：学过的词取并集，同一设备当天秒数取大
 * 不做实时同步：打开 / 回到前台 / 增删改后 / 每 5 分钟 / 手动点一下，各触发一次。
 */
object SyncManager {

    // 坚果云第三方应用授权不能直接往 /dav/ 根目录写新文件（会返回 404 ObjectNotFound），
    // 必须放在已授权文件夹里：用坚果云自带的「我的坚果云」目录（URL 编码形式）。
    const val SYNC_URL = "https://dav.jianguoyun.com/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/taotao-wordbook-sync.json"
    private const val PREF = "wordbook_sync"
    private const val KEY_USER = "webdav_user"
    private const val KEY_PASS = "webdav_pass"
    private const val KEY_LAST_AT = "last_sync_at"
    private const val KEY_LAST_OK = "last_sync_ok"
    private const val KEY_LAST_MSG = "last_sync_msg"

    private class SyncException(message: String) : Exception(message)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var syncing = false
    private var pending = false
    private var lastAttemptAt = 0L
    private val pendingCallbacks = ArrayList<(Boolean, String) -> Unit>()

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun user(c: Context): String = prefs(c).getString(KEY_USER, "")?.trim().orEmpty()
    fun pass(c: Context): String = prefs(c).getString(KEY_PASS, "")?.trim().orEmpty()
    fun isConfigured(c: Context): Boolean = user(c).isNotBlank() && pass(c).isNotBlank()

    fun setConfig(c: Context, user: String, pass: String) {
        prefs(c).edit()
            .putString(KEY_USER, user.trim())
            .putString(KEY_PASS, pass.trim())
            .apply()
    }

    fun lastSyncAt(c: Context): Long = prefs(c).getLong(KEY_LAST_AT, 0L)
    fun lastSyncOk(c: Context): Boolean = prefs(c).getBoolean(KEY_LAST_OK, false)
    fun lastSyncMsg(c: Context): String = prefs(c).getString(KEY_LAST_MSG, "").orEmpty()

    /** 抽屉里那一行的小字 */
    fun statusText(c: Context): String {
        if (!isConfigured(c)) return "未配置 · 配置后手机和电脑共用单词本"
        val at = lastSyncAt(c)
        if (at <= 0L) return "已配置 ${user(c)} · 还没同步过"
        val time = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
        return if (lastSyncOk(c)) "已同步 · $time · ${user(c)}"
        else "上次同步失败 · $time" + if (lastSyncMsg(c).isNotBlank()) " · ${lastSyncMsg(c)}" else ""
    }

    /**
     * 发起一次同步（后台线程跑，不阻塞界面）。
     * reason："manual" 手动 / "change" 增删改后 / "auto" 打开或回到前台 / "timer" 定时。
     * onDone 在主线程回调。
     */
    fun syncAsync(c: Context, reason: String = "auto", onDone: ((Boolean, String) -> Unit)? = null) {
        val app = c.applicationContext
        if (!isConfigured(app)) {
            if (reason == "manual") mainHandler.post { onDone?.invoke(false, "还没配置云同步账号") }
            return
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            // 刚同步过 6 秒内又打开/切回前台就不重复跑了
            if (!syncing && reason == "auto" && now - lastAttemptAt < 6000) return
            if (syncing) {
                pending = true
                if (onDone != null) pendingCallbacks.add(onDone)
                return
            }
            syncing = true
            lastAttemptAt = now
        }
        executor.execute {
            val result: Pair<Boolean, String> = try {
                doSync(app)
                Pair(true, "同步成功")
            } catch (e: SyncException) {
                val msg = e.message ?: "同步失败"
                saveFail(app, msg)
                Pair(false, msg)
            } catch (e: Exception) {
                val msg = "同步失败：网络不可用或坚果云连不上"
                saveFail(app, msg)
                Pair(false, msg)
            }
            val cbs: List<(Boolean, String) -> Unit>
            val again: Boolean
            synchronized(lock) {
                syncing = false
                again = pending
                pending = false
                cbs = pendingCallbacks.toList() + listOfNotNull(onDone)
                pendingCallbacks.clear()
            }
            mainHandler.post { for (cb in cbs) cb(result.first, result.second) }
            if (again) syncAsync(app, "pending")
        }
    }

    private fun saveFail(app: Context, msg: String) {
        prefs(app).edit()
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .putBoolean(KEY_LAST_OK, false)
            .putString(KEY_LAST_MSG, msg)
            .apply()
    }

    // ===================== 同步主流程 =====================

    private fun doSync(app: Context) {
        val u = user(app)
        val pw = pass(app)
        val remoteText = webdavGet(u, pw)

        val db = WordDbHelper(app)
        val localWords = db.allForSync().map { it.toSyncWord() }
        val localDays = StatsStore.exportDays(app)

        val mergedWords: List<SyncWord>
        val mergedDays: Map<String, StudyDay>
        if (remoteText.isNullOrBlank()) {
            mergedWords = mergeWords(localWords, emptyList())
            mergedDays = localDays
        } else {
            val doc = try {
                JSONObject(remoteText)
            } catch (e: Exception) {
                throw SyncException("云端文件格式不对，无法合并")
            }
            if (doc.optString("app") != "taotao-wordbook") {
                throw SyncException("云端文件不是涛涛单词的同步文件")
            }
            val remoteWords = parseWords(doc.optJSONArray("words"))
            val remoteDays = parseDays(doc.optJSONObject("stats")?.optJSONObject("days"))
            mergedWords = mergeWords(localWords, remoteWords)
            mergedDays = mergeDays(localDays, remoteDays)
        }

        // 先落到本机，再把合并结果传回云端
        for (w in mergedWords) {
            db.upsertSyncWord(w)
            if (w.deleted) AiHelper.forget(w.word)
        }
        StatsStore.applyMergedDays(app, mergedDays)

        val out = buildDoc(mergedWords, mergedDays)
        webdavPut(u, pw, out)

        prefs(app).edit()
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .putBoolean(KEY_LAST_OK, true)
            .putString(KEY_LAST_MSG, "")
            .apply()
    }

    private fun Word.toSyncWord(): SyncWord = SyncWord(
        word = word,
        phonetic = phonetic,
        meaning = meaning,
        example = example,
        exampleZh = exampleZh,
        synonyms = synonyms,
        forms = forms,
        aiNote = aiNote,
        createdAt = createdAt,
        updatedAt = if (updatedAt > 0L) updatedAt else createdAt,
        deleted = deleted,
        deletedAt = deletedAt
    )

    private fun str(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        return o.optString(key, "")
    }

    private fun parseWords(arr: JSONArray?): List<SyncWord> {
        if (arr == null) return emptyList()
        val out = ArrayList<SyncWord>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val w = str(o, "word").trim()
            if (w.isEmpty()) continue
            out.add(
                SyncWord(
                    word = w,
                    phonetic = str(o, "phonetic"),
                    meaning = str(o, "meaning"),
                    example = str(o, "example"),
                    exampleZh = str(o, "exampleZh"),
                    synonyms = str(o, "synonyms"),
                    forms = str(o, "forms"),
                    aiNote = str(o, "aiNote"),
                    createdAt = o.optLong("createdAt", 0L),
                    updatedAt = o.optLong("updatedAt", 0L),
                    deleted = o.optBoolean("deleted", false),
                    deletedAt = o.optLong("deletedAt", 0L)
                )
            )
        }
        return out
    }

    private fun parseDays(obj: JSONObject?): Map<String, StudyDay> {
        if (obj == null) return emptyMap()
        val out = HashMap<String, StudyDay>()
        for (date in obj.keys()) {
            val d = obj.optJSONObject(date) ?: continue
            val words = HashSet<String>()
            val wa = d.optJSONArray("words")
            if (wa != null) {
                for (i in 0 until wa.length()) {
                    val s = wa.optString(i, "").trim().lowercase(Locale.US)
                    if (s.isNotEmpty()) words.add(s)
                }
            }
            val secBy = HashMap<String, Long>()
            val so = d.optJSONObject("secBy")
            if (so != null) {
                for (k in so.keys()) {
                    val v = so.optLong(k, 0L)
                    if (v > 0) secBy[k] = v
                }
            }
            out[date] = StudyDay(words, secBy)
        }
        return out
    }

    private fun keyOf(word: String): String = word.trim().lowercase(Locale.US)

    private fun mergeWords(a: List<SyncWord>, b: List<SyncWord>): List<SyncWord> {
        val map = LinkedHashMap<String, SyncWord>()
        for (w in a) {
            val k = keyOf(w.word)
            if (k.isNotEmpty()) map[k] = w
        }
        for (w in b) {
            val k = keyOf(w.word)
            if (k.isEmpty()) continue
            val cur = map[k]
            map[k] = if (cur == null) w else mergeOne(cur, w)
        }
        return map.values.toList()
    }

    private fun mergeOne(a: SyncWord, b: SyncWord): SyncWord {
        val aNewer = a.updatedAt >= b.updatedAt
        val newer = if (aNewer) a else b
        val older = if (aNewer) b else a
        val out = newer.copy()
        val ca = if (a.createdAt > 0L) a.createdAt else b.createdAt
        val cb = if (b.createdAt > 0L) b.createdAt else a.createdAt
        out.createdAt = minOf(ca, cb)
        out.updatedAt = maxOf(a.updatedAt, b.updatedAt)
        if (newer.deleted) {
            // 最新状态是删除：墓碑胜出，内容清空
            out.deleted = true
            out.deletedAt = if (newer.deletedAt > 0L) newer.deletedAt else out.updatedAt
            out.phonetic = ""
            out.meaning = ""
            out.example = ""
            out.exampleZh = ""
            out.synonyms = ""
            out.forms = ""
            out.aiNote = ""
            return out
        }
        out.deleted = false
        out.deletedAt = 0L
        if (!older.deleted) {
            if (out.phonetic.isEmpty()) out.phonetic = older.phonetic
            if (out.meaning.isEmpty()) out.meaning = older.meaning
            if (out.example.isEmpty()) out.example = older.example
            if (out.exampleZh.isEmpty()) out.exampleZh = older.exampleZh
            if (out.synonyms.isEmpty()) out.synonyms = older.synonyms
            if (out.forms.isEmpty()) out.forms = older.forms
            if (out.aiNote.isEmpty()) out.aiNote = older.aiNote
        }
        return out
    }

    private fun mergeDays(a: Map<String, StudyDay>, b: Map<String, StudyDay>): Map<String, StudyDay> {
        val keys = LinkedHashSet<String>()
        keys.addAll(a.keys)
        keys.addAll(b.keys)
        val out = LinkedHashMap<String, StudyDay>()
        for (d in keys) {
            val da = a[d]
            val db = b[d]
            val words = HashSet<String>()
            da?.words?.let { words.addAll(it) }
            db?.words?.let { words.addAll(it) }
            val sec = HashMap<String, Long>()
            da?.secBy?.forEach { (k, v) -> sec[k] = maxOf(sec[k] ?: 0L, v) }
            db?.secBy?.forEach { (k, v) -> sec[k] = maxOf(sec[k] ?: 0L, v) }
            out[d] = StudyDay(words, sec)
        }
        return out
    }

    private fun buildDoc(words: List<SyncWord>, days: Map<String, StudyDay>): String {
        val wArr = JSONArray()
        for (w in words) {
            wArr.put(
                JSONObject().apply {
                    put("word", w.word)
                    put("phonetic", w.phonetic)
                    put("meaning", w.meaning)
                    put("example", w.example)
                    put("exampleZh", w.exampleZh)
                    put("synonyms", w.synonyms)
                    put("forms", w.forms)
                    put("aiNote", w.aiNote)
                    put("createdAt", w.createdAt)
                    put("updatedAt", w.updatedAt)
                    put("deleted", w.deleted)
                    put("deletedAt", w.deletedAt)
                }
            )
        }
        val daysObj = JSONObject()
        for ((date, d) in days) {
            daysObj.put(
                date,
                JSONObject().apply {
                    put("words", JSONArray(d.words.toList()))
                    put("secBy", JSONObject().apply {
                        for ((k, v) in d.secBy) put(k, v)
                    })
                }
            )
        }
        return JSONObject().apply {
            put("app", "taotao-wordbook")
            put("version", 1)
            put("updatedAt", System.currentTimeMillis())
            put("words", wArr)
            put("stats", JSONObject().put("days", daysObj))
        }.toString()
    }

    // ===================== WebDAV 读写 =====================

    private fun webdavGet(u: String, pw: String): String? {
        val req = Request.Builder()
            .url(SYNC_URL)
            .header("Authorization", Credentials.basic(u, pw))
            .get()
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                return when {
                    resp.code == 404 -> null
                    resp.code in 200..299 -> resp.body?.string()?.takeIf { it.isNotBlank() }
                    resp.code == 401 || resp.code == 403 ->
                        throw SyncException("坚果云账号或应用密码不对（${resp.code}）")
                    resp.code == 429 -> throw SyncException("坚果云请求太频繁，过一会儿再试（429）")
                    resp.code >= 500 -> throw SyncException("坚果云服务器暂时不可用（${resp.code}）")
                    else -> throw SyncException("读取云端失败（${resp.code}）")
                }
            }
        } catch (e: SyncException) {
            throw e
        } catch (e: Exception) {
            throw SyncException("连不上坚果云，检查一下网络")
        }
    }

    private fun webdavPut(u: String, pw: String, body: String) {
        val req = Request.Builder()
            .url(SYNC_URL)
            .header("Authorization", Credentials.basic(u, pw))
            .put(body.toRequestBody(jsonType))
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                when {
                    resp.code in 200..299 -> return
                    resp.code == 401 || resp.code == 403 ->
                        throw SyncException("坚果云账号或应用密码不对（${resp.code}）")
                    resp.code == 429 -> throw SyncException("坚果云请求太频繁，过一会儿再试（429）")
                    resp.code == 404 -> throw SyncException("上传到坚果云失败（404）：同步目录不存在或没有写入权限，请确认授权了「我的坚果云」文件夹")
                    resp.code >= 500 -> throw SyncException("坚果云服务器暂时不可用（${resp.code}）")
                    else -> throw SyncException("上传到云端失败（${resp.code}）")
                }
            }
        } catch (e: SyncException) {
            throw e
        } catch (e: Exception) {
            throw SyncException("连不上坚果云，检查一下网络")
        }
    }

    // ===================== 设置弹窗 =====================

    /** 抽屉「云同步」点开的弹窗：填坚果云账号和应用密码，保存后立刻同步 */
    fun showConfigDialog(activity: Activity, onChanged: (() -> Unit)? = null) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val tip = TextView(activity).apply {
            text = "手机和电脑共用同一个单词本：账号填坚果云注册邮箱，密码不是登录密码，而是「坚果云网页版 → 账户信息 → 安全选项 → 第三方应用管理 → 添加应用」生成的应用密码。"
            textSize = 12f
            setTextColor(activity.getColor(R.color.textHint))
        }
        val userInput = EditText(activity).apply {
            hint = "坚果云账号（注册邮箱）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            textSize = 14f
            setText(user(activity))
        }
        val passInput = EditText(activity).apply {
            hint = "应用密码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 14f
            setText(pass(activity))
        }
        val status = TextView(activity).apply {
            text = statusText(activity)
            textSize = 11f
            setTextColor(activity.getColor(R.color.textHint))
            setPadding(0, dp(8), 0, 0)
        }
        box.addView(tip)
        box.addView(userInput)
        box.addView(passInput)
        box.addView(status)

        val builder = AlertDialog.Builder(activity)
            .setTitle("云同步（坚果云 WebDAV）")
            .setView(box)
            .setPositiveButton("保存并同步", null)
            .setNegativeButton("取消", null)
        if (isConfigured(activity)) builder.setNeutralButton("立即同步", null)
        val dialog = builder.create()

        fun runManualSync() {
            onChanged?.invoke()
            Toast.makeText(activity.applicationContext, "正在同步…", Toast.LENGTH_SHORT).show()
            syncAsync(activity.applicationContext, "manual") { ok, msg ->
                Toast.makeText(
                    activity.applicationContext,
                    if (ok) "同步成功" else msg,
                    Toast.LENGTH_SHORT
                ).show()
                onChanged?.invoke()
            }
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val u = userInput.text.toString().trim()
                val p = passInput.text.toString().trim()
                if (u.isEmpty()) {
                    userInput.error = "请填写坚果云账号"
                    return@setOnClickListener
                }
                if (p.isEmpty()) {
                    passInput.error = "请填写应用密码"
                    return@setOnClickListener
                }
                setConfig(activity, u, p)
                dialog.dismiss()
                runManualSync()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                dialog.dismiss()
                runManualSync()
            }
        }
        dialog.show()
    }
}

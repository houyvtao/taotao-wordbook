package com.workbuddy.wordbook

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * AI 单词讲解（OpenAI 兼容接口，v4.0 起默认用智谱 GLM 免费模型 glm-4.7-flash）：
 * - 智谱 GLM-4.7-Flash：免费，注册即用，速度够快（默认）
 * - 硅基流动 SiliconFlow：9B 及以下小模型永久免费，免费池较慢（备用）
 * - DeepSeek：按量计费，想要更高质量可以自己换
 * API Key 只存在本机 SharedPreferences。
 */
object AiHelper {

    private const val PREF = "wordbook_settings"
    private const val KEY_API = "ai_deepseek_key"
    private const val KEY_MODEL = "ai_deepseek_model"
    private const val KEY_BASE = "ai_base_url"
    private const val KEY_MIGRATED = "ai_provider_zhipu_v1_migrated"
    private const val DEFAULT_MODEL = "glm-4.7-flash"
    const val DEFAULT_BASE = "https://open.bigmodel.cn/api/paas/v4"

    data class Preset(
        val label: String,
        val base: String,
        val model: String,
        val note: String
    )

    val PRESETS = listOf(
        Preset(
            label = "智谱 GLM（免费）",
            base = "https://open.bigmodel.cn/api/paas/v4",
            model = "glm-4.7-flash",
            note = "GLM-4.7-Flash 免费：去 bigmodel.cn 注册登录 → 控制台 → API Keys → 新建，把 Key 粘贴到下面即可"
        ),
        Preset(
            label = "硅基流动（免费不限量）",
            base = "https://api.siliconflow.cn/v1",
            model = "Qwen/Qwen3-8B",
            note = "9B 以下开源模型永久免费不限量，但免费池较慢：去 cloud.siliconflow.cn 注册创建 API Key"
        ),
        Preset(
            label = "DeepSeek（付费）",
            base = "https://api.deepseek.com",
            model = "deepseek-flash",
            note = "国内最快一档；按量计费很便宜：讲 1000 个单词约 1 元。去 platform.deepseek.com 充值并创建 API Key"
        )
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** 内存缓存：同一次打开 App 内同一个词只问一次 */
    private val cache = HashMap<String, String>()

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun apiKey(c: Context): String = prefs(c).getString(KEY_API, "")?.trim().orEmpty()

    fun baseUrl(c: Context): String {
        val b = prefs(c).getString(KEY_BASE, DEFAULT_BASE)?.trim().orEmpty()
        return b.ifBlank { DEFAULT_BASE }.trimEnd('/')
    }

    fun model(c: Context): String {
        val m = prefs(c).getString(KEY_MODEL, DEFAULT_MODEL)?.trim().orEmpty()
        if (m.isBlank()) return DEFAULT_MODEL
        // 旧版 DeepSeek 模型名已停用，自动换成当前的 Flash
        return when (m.lowercase()) {
            "deepseek-chat", "deepseek-reasoner", "deepseek-v4-flash" -> "deepseek-flash"
            else -> m
        }
    }

    fun hasKey(c: Context): Boolean = apiKey(c).isNotBlank()

    /**
     * 一次性迁移：v3.9 及以前用的是 DeepSeek / 硅基流动，v4.0 统一换成免费的智谱 GLM-4.7-Flash，
     * 并清掉旧厂商的 Key，让升级后第一次用 AI 时弹窗填智谱的 Key。
     */
    fun ensureMigrated(c: Context) {
        val p = prefs(c)
        if (p.getBoolean(KEY_MIGRATED, false)) return
        p.edit()
            .putString(KEY_BASE, DEFAULT_BASE)
            .putString(KEY_MODEL, DEFAULT_MODEL)
            .remove(KEY_API)
            .putBoolean(KEY_MIGRATED, true)
            .apply()
        cache.clear()
    }

    /** 已保存的讲解是否是当前正常新版式（带小数评分、空格没被吞、没有 null 残留），否则自动重讲 */
    fun isFreshNote(note: String): Boolean {
        if (!note.contains("【重要程度】")) return false
        if (note.contains("nullnull") || note.contains("【重要程度】null")) return false
        if (!Regex("\\d+\\.\\d\\s*/\\s*10").containsMatchIn(note)) return false
        // 正常讲解里英文例句一定有空格；被 bug 吞掉空格的讲解会变成一长串字母，空格极少
        if (note.count { it == ' ' } < 3) return false
        return Regex("[A-Za-z]{2,} [A-Za-z]{2,}").containsMatchIn(note)
    }

    /** 本次打开 App 后是否已经自动弹过首次配置框 */
    private var prompted = false

    /** 没配置过 Key 时，第一次用到 AI 自动弹一次配置框（取消后不再自动打扰，可点卡片手动填） */
    fun maybePromptConfig(activity: Activity, onSaved: (() -> Unit)? = null) {
        if (hasKey(activity) || prompted) return
        prompted = true
        showConfigDialog(activity, onSaved)
    }

    /** 抽屉里显示的一行状态 */
    fun providerName(c: Context): String {
        val base = baseUrl(c)
        val p = PRESETS.firstOrNull { it.base.trimEnd('/') == base }
        return if (p != null) p.label else "自定义接口"
    }

    fun setConfig(c: Context, key: String, base: String, model: String) {
        prefs(c).edit()
            .putString(KEY_API, key.trim())
            .putString(KEY_BASE, base.trim().ifBlank { DEFAULT_BASE }.trimEnd('/'))
            .putString(KEY_MODEL, model.trim().ifBlank { DEFAULT_MODEL })
            .apply()
        cache.clear()
    }

    /** 去掉模型可能输出的思考过程块（用字符串拼接避开尖括号标签转义） */
    private fun stripThink(raw: String): String {
        var out = raw
        val open = "<" + "think" + ">"
        val close = "<" + "/" + "think" + ">"
        while (true) {
            val a = out.indexOf(open)
            if (a < 0) break
            val b = out.indexOf(close, a)
            out = if (b < 0) out.substring(0, a) else out.substring(0, a) + out.substring(b + close.length)
        }
        return out
    }

    /** 删除单词时清掉内存里的讲解缓存（数据库里的随单词一起删除） */
    fun forget(word: String) {
        cache.remove(word.trim().lowercase())
    }

    data class Reply(val ok: Boolean, val text: String)

    private fun endpoint(c: Context): String {
        val b = baseUrl(c)
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    /**
     * 让 AI 讲一个词条。传入 onDelta 时用流式（SSE）边生成边回调已累积的文本，
     * 界面可以实时显示；不传则等整段返回。回调在主线程执行。
     */
    suspend fun explain(
        c: Context,
        word: String,
        meaning: String,
        force: Boolean = false,
        zhMode: Boolean = false,
        onDelta: ((String) -> Unit)? = null
    ): Reply = withContext(Dispatchers.IO) {
        val cacheKey = (if (zhMode) "zh:" else "") + word.trim().lowercase()
        if (!force) cache[cacheKey]?.let { return@withContext Reply(true, it) }

        val key = apiKey(c)
        if (key.isBlank()) return@withContext Reply(false, "还没有填写 API Key")

        try {
            val brief = meaning.split("\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(2)
                .joinToString("；")
            val prompt = buildString {
                if (zhMode) {
                    append("中文「$word」对应多个英文表达。请以雅思 8 分标准，给正在冲 8 分的学生梳理，")
                    append("用中文输出下面几部分（每个小标题单独起行，标题用【】，不要用任何 markdown 符号）：\n")
                    append("【重要程度】给这个中文意思在雅思听说读写里的重要程度打分，满分 10 分，")
                    append("格式「X.X/10」，保留一位小数（如 8.5/10、7.0/10），按重要程度更细致地区分，")
                    append("再用一句话说明原因（如口语 Part 1/3、写作 Task 2 常不常考，是否值得优先背）。\n")
                    append("【推荐表达】列出 6~10 个最常用的英文单词/短语（优先雅思高频，基础词和 8 分升级表达都要有），")
                    append("每个后面用括号标注：词性、语域（正式/中性/口语）、是 6~7 分常用还是 8 分升级表达、常见搭配。\n")
                    append("【作文例句】从推荐里选最合适的一个书面表达，写 1 个雅思写作 Task 2 议论文风格的例句（英文 + 中文翻译）。\n")
                    append("【口语例句】从推荐里选最合适的一个口语表达，写 1 个雅思口语 Part 3 自然口语句子（英文 + 中文翻译）。\n")
                    append("【高分例句】再写 1 个通用高分例句（英文 + 中文翻译），体现地道搭配或高级句式。\n")
                    if (brief.isNotBlank()) append("词典候选（可参考，不必全列）：$brief。\n")
                    append("用中文，总共 300~400 字。不要用 markdown 符号（如 **、#、- 列表）。")
                } else {
                    append("请以雅思 8 分标准，给正在冲 8 分的学生讲词条 \"$word\"（可能是单词、短语或句子）。")
                    if (brief.isNotBlank()) append("参考释义：$brief。")
                    append("\n请用中文输出下面几部分（每个小标题单独起行，标题用【】，不要用任何 markdown 符号）：\n")
                    append("【重要程度】给这个词条在雅思里的重要程度打分，满分 10 分，格式「X.X/10」，")
                    append("保留一位小数（如 8.5/10、7.0/10），按重要程度更细致地区分；")
                    append("再用一句话说明原因（在雅思口语/写作/阅读里出现的频率、是否值得优先背）。\n")
                    append("【8 分搭配与近义】给 4~6 个高频搭配、近义短语或升级表达，每个附简短中文；标出哪些是 8 分加分表达。\n")
                    append("【作文例句】写 1 个雅思写作 Task 2 议论文风格的例句（正式书面语境，英文 + 中文翻译）。\n")
                    append("【口语例句】写 1 个雅思口语 Part 3 自然口语句子（英文 + 中文翻译）。\n")
                    append("【高分例句】写 1 个通用高分例句（英文 + 中文翻译），体现地道搭配或高级句式。\n")
                    append("【易错提醒】常见中式英语或误用提醒；没有就写「无」。\n")
                    append("总共 300~400 字，信息要具体、可背可用，不要泛泛而谈。")
                }
            }
            val curModel = model(c)
            val payload = JSONObject().apply {
                put("model", curModel)
                put("stream", onDelta != null)
                put("temperature", 0.6)
                put("max_tokens", 1400)
                // 硅基流动上的 Qwen3 系列默认会先"思考"，关掉能快很多，讲单词不需要
                if (baseUrl(c).contains("siliconflow", ignoreCase = true) &&
                    curModel.contains("qwen3", ignoreCase = true)
                ) {
                    put("enable_thinking", false)
                }
                // 智谱 GLM-4.7 系列默认也会先"思考"，关掉直接出讲解，快很多
                if (baseUrl(c).contains("bigmodel.cn", ignoreCase = true)) {
                    put("thinking", JSONObject().put("type", "disabled"))
                }
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", "你是一位资深雅思老师，雅思 8.5 分水平，熟悉雅思口语和写作评分标准（词汇资源 Lexical Resource 7~8 分的要求：灵活使用多样词汇、地道搭配、准确语域）。你擅长用中文帮学生记单词、短语和地道表达，回答不加 Markdown 标记。")
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", prompt)
                    })
                })
            }
            val request = Request.Builder()
                .url(endpoint(c))
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonType))
                .build()

            val reply = client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Reply(false, when (resp.code) {
                        401, 403 -> "API Key 无效或已过期，请重新填写"
                        402 -> "账户余额不足，请更换免费模型或充值"
                        429 -> "请求太频繁或免费额度用完了，歇一会儿再试"
                        else -> "AI 服务暂时不可用（${resp.code}），稍后再试"
                    })
                }
                if (onDelta != null) {
                    // 流式：SSE 每来一小段就回调一次已累积的文本，界面边生成边显示
                    val sb = StringBuilder()
                    resp.body?.byteStream()?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        var line: String?
                        while (true) {
                            line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (!trimmed.startsWith("data:")) continue
                            val data = trimmed.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            if (data == "[DONE]") break
                            try {
                                val deltaObj = JSONObject(data)
                                    .optJSONArray("choices")?.optJSONObject(0)
                                    ?.optJSONObject("delta")
                                val delta = (deltaObj?.opt("content") as? String).orEmpty()
                                if (delta.isNotEmpty()) {
                                    sb.append(delta)
                                    val cur = stripThink(sb.toString())
                                    withContext(Dispatchers.Main) { onDelta(cur) }
                                }
                            } catch (ignored: Exception) {
                            }
                        }
                    }
                    val text = stripThink(sb.toString()).trim()
                    if (text.isBlank()) Reply(false, "AI 没有返回内容，请重试")
                    else Reply(true, text)
                } else {
                    val raw = resp.body?.string().orEmpty()
                    val content = JSONObject(raw)
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content", "")
                        ?.let { stripThink(it) }
                        ?.trim()
                        .orEmpty()
                    if (content.isBlank()) Reply(false, "AI 没有返回内容，请重试")
                    else Reply(true, content)
                }
            }
            if (reply.ok) cache[cacheKey] = reply.text
            reply
        } catch (e: Exception) {
            Reply(false, "网络连接失败，请检查网络后重试")
        }
    }

    /** 弹窗填写服务商 / 接口地址 / API Key / 模型，保存后回调（抽屉、详情页、查词页共用） */
    fun showConfigDialog(activity: Activity, onSaved: (() -> Unit)? = null) {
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
            text = "默认智谱 GLM-4.7-Flash（免费）：去 bigmodel.cn 注册登录 → 控制台 → API Keys → 新建，粘贴到下面即可；Key 只保存在这台手机上，填一次就行。"
            textSize = 12f
            setTextColor(activity.getColor(R.color.textHint))
        }

        val presetRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val baseInput = EditText(activity).apply {
            hint = "接口地址（Base URL）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            textSize = 13f
            setText(baseUrl(activity))
            setSelection(text.length)
        }
        val keyInput = EditText(activity).apply {
            hint = "API Key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 14f
            setText(apiKey(activity))
            setSelection(text.length)
        }
        val modelInput = EditText(activity).apply {
            hint = "模型名，例如 glm-4.7-flash"
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 14f
            setText(model(activity))
            setSelection(text.length)
        }
        val presetTip = TextView(activity).apply {
            textSize = 11f
            setTextColor(activity.getColor(R.color.textHint))
            setPadding(0, dp(6), 0, dp(2))
        }

        fun applyPreset(p: Preset) {
            baseInput.setText(p.base)
            modelInput.setText(p.model)
            presetTip.text = p.note
        }

        val currentBase = baseUrl(activity)
        for (p in PRESETS) {
            val chip = TextView(activity).apply {
                text = p.label
                textSize = 13f
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setBackgroundResource(R.drawable.bg_chip)
                setTextColor(activity.getColor(
                    if (p.base.trimEnd('/') == currentBase) R.color.primary else R.color.textBody
                ))
                setOnClickListener { applyPreset(p) }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            presetRow.addView(chip, lp)
        }
        presetTip.text = PRESETS.firstOrNull { it.base.trimEnd('/') == currentBase }?.note
            ?: "自定义：任何兼容 OpenAI 的接口都可以"

        // 三个预设横着放，窄屏放不下可以左右滑
        val presetScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetRow)
        }

        box.addView(tip)
        box.addView(presetScroll)
        box.addView(presetTip)
        box.addView(baseInput)
        box.addView(keyInput)
        box.addView(modelInput)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("AI 讲解设置")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val k = keyInput.text.toString().trim()
                if (k.isEmpty()) {
                    keyInput.error = "请填写 API Key"
                    return@setOnClickListener
                }
                val b = baseInput.text.toString().trim()
                if (b.isEmpty()) {
                    baseInput.error = "请填写接口地址"
                    return@setOnClickListener
                }
                setConfig(activity, k, b, modelInput.text.toString())
                Toast.makeText(activity, "已保存，AI 讲解将自动出现", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                onSaved?.invoke()
            }
        }
        dialog.show()
    }
}

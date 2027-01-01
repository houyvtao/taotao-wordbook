package com.workbuddy.wordbook

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 单词详情页：完整释义 + 例句（点读）+ AI 讲解 + 词形 + 近义词，学会可删除 */
class WordDetailActivity : AppCompatActivity() {

    private lateinit var db: WordDbHelper
    private lateinit var tts: TtsPlayer
    private var word: Word? = null
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)
        UiUtil.applyStatusBarInset(findViewById(R.id.rootDetail))

        db = WordDbHelper(this)
        tts = TtsPlayer(this)

        val wordText = intent.getStringExtra("word") ?: ""
        val w = db.getByWord(wordText)
        if (w == null) {
            Toast.makeText(this, "单词不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        word = w
        StatsStore.markStudied(this, w.word)

        // 进入详情页自动朗读一遍单词：非显词模式点进来也能立刻听到发音
        window.decorView.postDelayed({
            if (!isFinishing && !isDestroyed) tts.speak(w.word)
        }, 280)

        findViewById<TextView>(R.id.textDetailWord).text = w.word
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            .format(Date(w.createdAt))
        findViewById<TextView>(R.id.textDetailMeta).text =
            buildString {
                if (w.phonetic.isNotBlank()) append("${w.phonetic}　")
                append("$date 收录")
            }
        findViewById<TextView>(R.id.textDetailMeaning).text = w.meaning

        val layoutExample = findViewById<LinearLayout>(R.id.layoutExample)
        if (w.example.isNotBlank()) {
            layoutExample.visibility = View.VISIBLE
            findViewById<TextView>(R.id.textExampleEn).text = w.example
            findViewById<TextView>(R.id.textExampleZh).text =
                w.exampleZh.ifBlank { "（翻译暂缺）" }
        }
        findViewById<View>(R.id.imageSpeakExample)?.setOnClickListener {
            if (w.example.isNotBlank()) tts.speak(w.example)
        }

        // AI 讲解：已保存过就直接显示；没有保存过且有 Key 就进页面自动生成；没配 Key 提示去配置
        val btnAi = findViewById<TextView>(R.id.btnAiExplain)
        val textAiResult = findViewById<TextView>(R.id.textAiResult)
        val textAiTip = findViewById<TextView>(R.id.textAiTip)
        val savedIsNew = AiHelper.isFreshNote(w.aiNote)
        if (w.aiNote.isNotBlank() && savedIsNew) {
            textAiResult.setTextColor(getColor(R.color.textBody))
            textAiResult.text = w.aiNote
            textAiResult.visibility = View.VISIBLE
            btnAi.text = "重新生成"
            textAiTip.text = "已保存 · 由 AI 生成"
            btnAi.setOnClickListener {
                startAiExplain(w, textAiResult, btnAi, textAiTip, force = true)
            }
        } else if (AiHelper.hasKey(this)) {
            btnAi.setOnClickListener {
                startAiExplain(w, textAiResult, btnAi, textAiTip, force = true)
            }
            // 进详情页自动生成，不用手点；旧版格式的讲解也自动按新标准重讲
            startAiExplain(w, textAiResult, btnAi, textAiTip, force = w.aiNote.isNotBlank())
        } else {
            textAiTip.text = "配置 AI 后，进详情页会自动出讲解"
            btnAi.text = "去配置"
            btnAi.setOnClickListener {
                AiHelper.showConfigDialog(this) { startAiExplain(w, textAiResult, btnAi, textAiTip) }
            }
            // 升级后第一次用到 AI：自动弹一次填 Key 窗口
            AiHelper.maybePromptConfig(this) { startAiExplain(w, textAiResult, btnAi, textAiTip) }
        }

        // 词形：优先用收藏时存下的词形变化（手机存的、电脑端同步来的都在这）；
        // 老数据没存过，就从释义里的词性前缀现场推算
        val layoutForms = findViewById<FlowLayout>(R.id.layoutForms)
        val layoutFormsCard = findViewById<View>(R.id.layoutFormsCard)
        val forms = parseStoredForms(w.forms).ifEmpty {
            val posTags = mutableSetOf<String>()
            for (line in w.meaning.split("\n")) {
                val t = line.trim().lowercase()
                if (t.startsWith("n.") || t.contains("noun.")) posTags.add("noun")
                if (t.startsWith("v.") || t.startsWith("vt.") || t.startsWith("vi.") ||
                    t.startsWith("vt&vi.") || t.contains("verb.")
                ) posTags.add("verb")
                if (t.startsWith("adj.") || t.contains("adjective.")) posTags.add("adjective")
            }
            WordForms.forWord(w.word, posTags)
        }
        layoutForms.removeAllViews()
        layoutFormsCard.visibility = if (forms.isEmpty()) View.GONE else View.VISIBLE
        for (f in forms) {
            layoutForms.addView(chip("${f.word} · ${f.label}", R.drawable.bg_form) {
                tts.speak(f.word)
            })
        }

        // 近义词
        val layoutSynonyms = findViewById<FlowLayout>(R.id.layoutSynonyms)
        val layoutSynonymsCard = findViewById<View>(R.id.layoutSynonymsCard)
        val synonyms = w.synonyms.split(",").map { it.trim() }.filter { it.isNotBlank() }
        layoutSynonyms.removeAllViews()
        layoutSynonymsCard.visibility = if (synonyms.isEmpty()) View.GONE else View.VISIBLE
        for (syn in synonyms) {
            layoutSynonyms.addView(chip(syn, R.drawable.bg_synonym) { tts.speak(syn) })
        }

        findViewById<TextView>(R.id.btnSpeakWord).setOnClickListener { tts.speak(w.word) }
        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnReview).setOnClickListener {
            tts.speak(w.word)
            Toast.makeText(this, "跟着读一遍：${w.word}", Toast.LENGTH_SHORT).show()
        }
        findViewById<TextView>(R.id.btnDelete).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("学会了？")
                .setMessage("把 \"${w.word}\" 从单词本里删掉吗？")
                .setPositiveButton("删掉") { _, _ ->
                    AiHelper.forget(w.word)
                    // 删完再返回，保证回到单词本时刷新出的列表里已经没有这个词
                    Thread {
                        db.delete(w.id)
                        // 把删除同步给电脑端
                        SyncManager.syncAsync(applicationContext, "change")
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    }.start()
                }
                .setNegativeButton("再想想", null)
                .show()
        }
    }

    /** 调用 AI 生成讲解：先显示「思考中」，返回后原地展示 */
    private fun startAiExplain(
        w: Word,
        textAiResult: TextView,
        btnAi: TextView,
        textAiTip: TextView,
        force: Boolean = false
    ) {
        btnAi.isEnabled = false
        btnAi.text = "思考中…"
        btnAi.alpha = 0.6f
        val firstTime = textAiResult.visibility != View.VISIBLE
        if (firstTime) {
            textAiResult.visibility = View.VISIBLE
            textAiResult.text = "AI 正在组织语言…"
            textAiResult.alpha = 0.6f
        } else {
            textAiResult.alpha = 0.5f
        }
        textAiTip.text = "AI 正在讲解…"

        uiScope.launch {
            val reply = AiHelper.explain(
                this@WordDetailActivity, w.word, w.meaning, force = force,
                onDelta = { partial ->
                    // 流式增量：边生成边显示
                    if (!isFinishing && !isDestroyed) {
                        textAiResult.alpha = 1f
                        textAiResult.text = partial
                    }
                }
            )
            if (isFinishing || isDestroyed) return@launch
            btnAi.isEnabled = true
            btnAi.text = "重新生成"
            btnAi.alpha = 1f
            textAiResult.alpha = 1f
            if (reply.ok) {
                textAiResult.setTextColor(getColor(R.color.textBody))
                textAiResult.text = reply.text
                textAiResult.visibility = View.VISIBLE
                textAiTip.text = "已保存 · 由 AI 生成"
                // 跟着单词一起存进本地数据库：下次点开直接显示，删词时一起清掉
                Thread {
                    db.saveAiNote(w.word, reply.text)
                    // 手机端生成的讲解也传上云，电脑端马上能同步到
                    SyncManager.syncAsync(applicationContext, "change")
                }.start()
            } else if (w.aiNote.isNotBlank()) {
                // 生成失败就保留上次保存的讲解
                textAiResult.setTextColor(getColor(R.color.textBody))
                textAiResult.text = w.aiNote
                textAiResult.visibility = View.VISIBLE
                textAiTip.text = "生成失败：${reply.text}"
            } else {
                textAiResult.setTextColor(getColor(R.color.textSecondary))
                textAiResult.text = reply.text
                textAiTip.text = "AI 讲解未生成"
            }
        }
    }

    /** 解析收藏时存下的词形变化 JSON：[{"label":"复数","word":"..."}]，格式不对就返回空列表 */
    private fun parseStoredForms(raw: String): List<WordForms.Form> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<WordForms.Form>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val label = o.optString("label", "")
                val word = o.optString("word", "")
                if (label.isNotBlank() && word.isNotBlank()) out.add(WordForms.Form(label, word))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun chip(text: String, bgRes: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            setPadding(22, 10, 22, 10)
            setTextColor(getColor(R.color.textBody))
            setBackgroundResource(bgRes)
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        tts.shutdown()
    }
}

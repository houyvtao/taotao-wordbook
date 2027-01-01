package com.workbuddy.wordbook

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 全屏查词页：顶部搜索框自动弹键盘，下方最近查过，
 * 结果含释义/例句（可点读）/词形变化/近义词，星标一键收藏或取消。
 */
class SearchActivity : AppCompatActivity() {

    private lateinit var db: WordDbHelper
    private lateinit var tts: TtsPlayer
    private lateinit var editLookup: EditText
    private lateinit var layoutHistory: LinearLayout
    private lateinit var scrollHistory: View
    private lateinit var textHistoryTitle: View
    private lateinit var layoutResult: View
    private lateinit var layoutLoading: View
    private lateinit var layoutExample: View
    private lateinit var layoutFormsCard: View
    private lateinit var layoutSynonymsCard: View
    private lateinit var layoutForms: FlowLayout
    private lateinit var layoutSynonyms: FlowLayout
    private lateinit var textResultWord: TextView
    private lateinit var textResultPhonetic: TextView
    private lateinit var textResultMeaning: TextView
    private lateinit var textExampleEn: TextView
    private lateinit var textExampleZh: TextView
    private lateinit var imageStar: android.widget.ImageView
    private lateinit var scrollSuggest: View
    private lateinit var layoutSuggest: LinearLayout
    private lateinit var scrollResult: View
    private lateinit var layoutZhWords: FlowLayout
    private lateinit var btnSpeakWord: TextView

    private var currentWord: String? = null
    private var currentEntry: DictionaryApi.Entry? = null
    private var lookupJob: Job? = null
    private var suggestJob: Job? = null
    private var aiJob: Job? = null
    /** 当前单词的 AI 讲解（收藏时一并存进单词本） */
    private var currentAiNote: String = ""
    /** 页内回退栈：从「解释」点进 explain 后，按返回能回到「解释」的结果页 */
    private val navStack = ArrayDeque<String>()
    private var pendingPrev: String? = null
    /** 点联想词回填输入框时，跳过监听器免得又弹一次联想 */
    private var skipSuggest = false
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        UiUtil.applyStatusBarInset(findViewById(R.id.rootSearch))

        db = WordDbHelper(this)
        tts = TtsPlayer(this)

        editLookup = findViewById(R.id.editLookup)
        layoutHistory = findViewById(R.id.layoutHistory)
        scrollHistory = findViewById(R.id.scrollHistory)
        textHistoryTitle = findViewById(R.id.textHistoryTitle)
        layoutResult = findViewById(R.id.layoutResult)
        layoutLoading = findViewById(R.id.layoutLoading)
        layoutExample = findViewById(R.id.layoutExample)
        layoutFormsCard = findViewById(R.id.layoutFormsCard)
        layoutSynonymsCard = findViewById(R.id.layoutSynonymsCard)
        layoutForms = findViewById(R.id.layoutForms)
        layoutSynonyms = findViewById(R.id.layoutSynonyms)
        textResultWord = findViewById(R.id.textResultWord)
        textResultPhonetic = findViewById(R.id.textResultPhonetic)
        textResultMeaning = findViewById(R.id.textResultMeaning)
        textExampleEn = findViewById(R.id.textExampleEn)
        textExampleZh = findViewById(R.id.textExampleZh)
        imageStar = findViewById(R.id.imageStar)
        scrollSuggest = findViewById(R.id.scrollSuggest)
        layoutSuggest = findViewById(R.id.layoutSuggest)
        scrollResult = findViewById(R.id.scrollResult)
        layoutZhWords = findViewById(R.id.layoutZhWords)
        btnSpeakWord = findViewById(R.id.btnSpeakWord)

        findViewById<TextView>(R.id.btnSearch).setOnClickListener { doLookup() }
        editLookup.setOnEditorActionListener { _, actionId, event ->
            val handled = actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_UNSPECIFIED ||
                    actionId == EditorInfo.IME_ACTION_NONE ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                            event.action == KeyEvent.ACTION_DOWN)
            if (handled) {
                doLookup()
                true
            } else false
        }
        btnSpeakWord.setOnClickListener {
            currentWord?.let { w -> tts.speak(w) }
        }
        findViewById<View>(R.id.imageSpeakExample).setOnClickListener {
            val ex = currentEntry?.example
            if (!ex.isNullOrBlank()) tts.speak(ex)
        }
        imageStar.setOnClickListener { toggleFavorite() }

        // 边打边猜：输入变化后 300ms 出联想
        editLookup.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                if (skipSuggest) return
                val q = s?.toString()?.trim() ?: ""
                if (q.isEmpty()) {
                    hideSuggest()
                    renderHistory()
                } else {
                    requestSuggestions(q)
                }
            }

            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        renderHistory()
        editLookup.post {
            editLookup.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(editLookup, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun chip(text: String, bgRes: Int, textColor: Int, onClick: (() -> Unit)? = null): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            setPadding(22, 10, 22, 10)
            setTextColor(textColor)
            setBackgroundResource(bgRes)
            if (onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
            }
        }
    }

    private fun renderHistory() {
        layoutHistory.removeAllViews()
        val history = HistoryStore.load(this)
        val has = history.isNotEmpty()
        scrollHistory.visibility = if (has) View.VISIBLE else View.GONE
        textHistoryTitle.visibility = if (has) View.VISIBLE else View.GONE
        for (word in history) {
            val c = chip(word, R.drawable.bg_chip, getColor(R.color.primary)) {
                editLookup.setText(word)
                doLookup()
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = 16
            layoutHistory.addView(c, lp)
        }
    }

    // ===================== 边打边猜 =====================

    /** 输入变化后延迟 300ms 取联想词，连续打字只发最后一次 */
    private fun requestSuggestions(q: String) {
        suggestJob?.cancel()
        suggestJob = scope.launch {
            delay(300)
            val online = withContext(Dispatchers.IO) { DictionaryApi.suggest(q, 10) }
            val local = withContext(Dispatchers.IO) { db.searchPrefix(q, 10) }

            val items = mutableListOf<Pair<String, String>>()
            // 单词本里已有的词排最前，标出来
            for (w in local) {
                items.add(w.word to "我的单词本 · " + firstLine(w.meaning))
            }
            for (s in online) {
                if (items.none { it.first.equals(s.word, ignoreCase = true) }) {
                    items.add(s.word to s.explain)
                }
            }
            if (items.isEmpty()) {
                hideSuggest()
                return@launch
            }
            renderSuggestions(items.take(10))
        }
    }

    private fun firstLine(s: String): String {
        val line = s.split("\n").firstOrNull()?.trim() ?: ""
        return if (line.length > 24) line.substring(0, 24) + "…" else line
    }

    private fun renderSuggestions(items: List<Pair<String, String>>) {
        layoutSuggest.removeAllViews()
        for ((word, explain) in items) {
            val row = layoutInflater.inflate(R.layout.item_suggest, layoutSuggest, false)
            row.findViewById<TextView>(R.id.textSuggestWord).text = word
            val tvExplain = row.findViewById<TextView>(R.id.textSuggestExplain)
            tvExplain.text = explain
            tvExplain.visibility = if (explain.isBlank()) View.GONE else View.VISIBLE
            row.setOnClickListener {
                skipSuggest = true
                editLookup.setText(word)
                editLookup.setSelection(word.length)
                skipSuggest = false
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(editLookup.windowToken, 0)
                hideSuggest()
                doLookup()
            }
            layoutSuggest.addView(row)
        }
        scrollSuggest.visibility = View.VISIBLE
        scrollResult.visibility = View.GONE
        layoutLoading.visibility = View.GONE
        textHistoryTitle.visibility = View.GONE
        scrollHistory.visibility = View.GONE
    }

    private fun hideSuggest() {
        suggestJob?.cancel()
        scrollSuggest.visibility = View.GONE
        layoutSuggest.removeAllViews()
        scrollResult.visibility = View.VISIBLE
    }

    private fun doLookup(pushNav: Boolean = true) {
        val word = editLookup.text.toString().trim()
        if (word.isEmpty()) return

        // 记录从哪个结果跳过来的，查成功后压栈，供返回时回退
        pendingPrev = if (pushNav) currentWord?.takeIf { !it.equals(word, ignoreCase = true) } else null

        // 搜索即收起键盘，不挡结果
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(editLookup.windowToken, 0)
        hideSuggest()

        layoutResult.visibility = View.GONE
        layoutLoading.visibility = View.VISIBLE
        findViewById<TextView>(R.id.textHintHistory).visibility = View.GONE
        aiJob?.cancel()
        currentAiNote = ""

        // 输入里有中文：走「中文 → 英文单词」这条线
        if (word.any { it.code in 0x4E00..0x9FFF }) {
            doZhLookup(word)
            return
        }

        lookupJob?.cancel()
        lookupJob = scope.launch {
            val entry = withContext(Dispatchers.IO) { DictionaryApi.lookup(word) }
            layoutLoading.visibility = View.GONE

            if (entry.phonetic.isBlank() && entry.chineseDef.isBlank() &&
                entry.englishDef.isBlank()) {
                pendingPrev = null
                Toast.makeText(this@SearchActivity,
                    "没查到 \"$word\"，检查一下拼写或网络", Toast.LENGTH_SHORT).show()
                return@launch
            }

            currentWord = word
            pendingPrev?.let { navStack.addLast(it) }
            pendingPrev = null
            currentEntry = entry
            StatsStore.markStudied(this@SearchActivity, word)
            HistoryStore.push(this@SearchActivity, word)

            textResultWord.text = word
            textResultPhonetic.visibility = View.VISIBLE
            textResultPhonetic.text = entry.phonetic
            btnSpeakWord.visibility = View.VISIBLE
            imageStar.visibility = View.VISIBLE
            layoutZhWords.visibility = View.GONE
            layoutZhWords.removeAllViews()
            val meaningText = buildString {
                if (entry.chineseDef.isNotBlank()) append(entry.chineseDef)
                if (entry.englishDef.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append(entry.englishDef)
                }
            }
            textResultMeaning.text = meaningText

            val hasExample = entry.example.isNotBlank()
            layoutExample.visibility = if (hasExample) View.VISIBLE else View.GONE
            if (hasExample) {
                textExampleEn.text = entry.example
                textExampleZh.text = entry.exampleZh.ifBlank { "（翻译暂缺）" }
            }

            // 词形变化：词典返回的权威数据优先，否则本地推算
            val forms = if (entry.forms.isNotEmpty()) entry.forms
            else WordForms.forWord(word, entry.posTags)
            layoutForms.removeAllViews()
            layoutFormsCard.visibility = if (forms.isEmpty()) View.GONE else View.VISIBLE
            for (f in forms) {
                val c = chip("${f.word} · ${f.label}", R.drawable.bg_form,
                    getColor(R.color.textBody)) { tts.speak(f.word) }
                layoutForms.addView(c)
            }

            // 近义词
            layoutSynonyms.removeAllViews()
            layoutSynonymsCard.visibility =
                if (entry.synonyms.isEmpty()) View.GONE else View.VISIBLE
            for (syn in entry.synonyms) {
                val c = chip(syn, R.drawable.bg_synonym, getColor(R.color.synonymText)) {
                    editLookup.setText(syn)
                    doLookup()
                }
                layoutSynonyms.addView(c)
            }

            updateStar(db.contains(word))
            layoutResult.visibility = View.VISIBLE
            renderHistory()
            // 查完自动朗读一遍发音（返回上一级时不再重复读）
            if (pushNav) tts.speak(word)
            // 查完自动出 AI 讲解，不用手点
            loadAi(word, meaningText)

            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(editLookup.windowToken, 0)
        }
    }

    /** 中文查英文：列出相关英文单词（可点进去看详解），下面自动出 AI 解析 */
    private fun doZhLookup(word: String) {
        lookupJob?.cancel()
        lookupJob = scope.launch {
            val list = withContext(Dispatchers.IO) { DictionaryApi.suggestEnglish(word) }
            layoutLoading.visibility = View.GONE
            if (list.isEmpty()) {
                pendingPrev = null
                Toast.makeText(this@SearchActivity,
                    "没找到「$word」对应的英文，换个说法试试", Toast.LENGTH_SHORT).show()
                return@launch
            }

            currentWord = word
            pendingPrev?.let { navStack.addLast(it) }
            pendingPrev = null
            currentEntry = null
            StatsStore.markStudied(this@SearchActivity, word)
            HistoryStore.push(this@SearchActivity, word)

            // 中文结果页不需要读音/收藏/例句/词形/近义词
            textResultWord.text = word
            textResultPhonetic.visibility = View.VISIBLE
            textResultPhonetic.text = "中文 → 英文"
            btnSpeakWord.visibility = View.GONE
            imageStar.visibility = View.GONE
            layoutExample.visibility = View.GONE
            layoutFormsCard.visibility = View.GONE
            layoutSynonymsCard.visibility = View.GONE
            layoutZhWords.removeAllViews()
            layoutZhWords.visibility = View.VISIBLE
            textResultMeaning.text = "相关英文单词（点一下查看详解）"
            for (zw in list) {
                val c = chip("${zw.word} · ${zw.zh}", R.drawable.bg_chip, getColor(R.color.primary)) {
                    skipSuggest = true
                    editLookup.setText(zw.word)
                    editLookup.setSelection(zw.word.length)
                    skipSuggest = false
                    doLookup()
                }
                layoutZhWords.addView(c)
            }

            layoutResult.visibility = View.VISIBLE
            renderHistory()
            val candidates = list.take(12).joinToString("、") { it.word }
            loadAi(word, candidates, zhMode = true)

            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(editLookup.windowToken, 0)
        }
    }

    /** 查词结果下方的 AI 讲解：已保存的直接显示；有 Key 自动生成；没 Key 提示去配置 */
    private fun loadAi(word: String, meaning: String, zhMode: Boolean = false) {
        aiJob?.cancel()
        currentAiNote = ""
        val aiCard = findViewById<View>(R.id.layoutAiCard)
        val textAi = findViewById<TextView>(R.id.textAiResultSearch)
        val tip = findViewById<TextView>(R.id.textAiTipSearch)
        aiCard.visibility = View.VISIBLE
        aiCard.setOnClickListener(null)

        val rawSaved = if (zhMode) "" else db.getByWord(word)?.aiNote.orEmpty()
        // 旧版格式（没有【重要程度】）不算已保存，有 Key 时按新标准重新生成
        val saved = if (AiHelper.isFreshNote(rawSaved)) rawSaved else ""
        if (saved.isNotBlank()) {
            currentAiNote = saved
            textAi.visibility = View.VISIBLE
            textAi.alpha = 1f
            textAi.text = saved
            tip.text = "已保存 · 由 AI 生成"
            return
        }
        if (!AiHelper.hasKey(this)) {
            if (rawSaved.isNotBlank()) {
                currentAiNote = rawSaved
                textAi.visibility = View.VISIBLE
                textAi.alpha = 1f
                textAi.text = rawSaved
                tip.text = "旧版讲解 · 配置 AI 后可更新为新版"
                return
            }
            textAi.visibility = View.GONE
            tip.text = "还没配置 AI：点这里填 API Key（免费模型），之后查词会自动出讲解"
            aiCard.setOnClickListener {
                AiHelper.showConfigDialog(this) { loadAi(word, meaning, zhMode) }
            }
            // 升级后第一次用到 AI：自动弹一次填 Key 窗口
            AiHelper.maybePromptConfig(this) { loadAi(word, meaning, zhMode) }
            return
        }

        textAi.visibility = View.VISIBLE
        textAi.alpha = 0.6f
        textAi.text = "AI 正在讲解…"
        tip.text = "AI 正在组织语言…"
        aiJob = scope.launch {
            val reply = AiHelper.explain(
                this@SearchActivity, word, meaning, zhMode = zhMode,
                onDelta = { partial ->
                    // 流式增量：边生成边显示
                    if (currentWord == word) {
                        textAi.alpha = 1f
                        textAi.text = partial
                    }
                }
            )
            if (currentWord != word) return@launch
            textAi.alpha = 1f
            if (reply.ok) {
                currentAiNote = reply.text
                textAi.text = reply.text
                tip.text = "由 AI 生成 · 收藏后随单词一起保存"
                // 这个词如果已经在单词本里，同步把讲解存进去
                if (db.getByWord(word) != null) {
                    withContext(Dispatchers.IO) { db.saveAiNote(word, reply.text) }
                    tip.text = "已保存 · 由 AI 生成"
                    // 手机端刚生成的讲解也传上云，电脑端就能直接看到
                    SyncManager.syncAsync(applicationContext, "change")
                }
            } else {
                textAi.text = reply.text
                tip.text = "AI 讲解未生成"
            }
        }
    }

    /** 系统返回键 / 返回手势：有上一级查询结果就先回退，否则才退出到单词本 */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (navStack.isNotEmpty() && layoutResult.visibility == View.VISIBLE) {
            val prev = navStack.removeLast()
            skipSuggest = true
            editLookup.setText(prev)
            editLookup.setSelection(prev.length)
            skipSuggest = false
            doLookup(pushNav = false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun toggleFavorite() {
        val word = currentWord ?: return
        val entry = currentEntry ?: return
        val inBook = db.contains(word)
        if (inBook) {
            Thread {
                db.getByWord(word)?.let { db.delete(it.id) }
                AiHelper.forget(word)
                SyncManager.syncAsync(applicationContext, "change")
            }.start()
            updateStar(false)
            Toast.makeText(this, "已取消收藏", Toast.LENGTH_SHORT).show()
        } else {
            // 词形变化跟着单词一起存：详情页直接用，还能同步给电脑端
            val forms = if (entry.forms.isNotEmpty()) entry.forms
            else WordForms.forWord(word, entry.posTags)
            val ok = db.insert(
                word = word,
                phonetic = entry.phonetic,
                meaning = buildString {
                    if (entry.chineseDef.isNotBlank()) append(entry.chineseDef)
                    if (entry.englishDef.isNotBlank()) {
                        if (isNotEmpty()) append("\n")
                        append(entry.englishDef)
                    }
                },
                example = entry.example,
                exampleZh = entry.exampleZh,
                synonyms = entry.synonyms.joinToString(","),
                aiNote = currentAiNote,
                forms = formsToJson(forms)
            )
            updateStar(ok)
            if (ok) {
                // 收藏前 AI 已经讲完的话，提示语从"收藏后保存"换成"已保存"
                if (currentAiNote.isNotBlank() && AiHelper.isFreshNote(currentAiNote)) {
                    findViewById<TextView>(R.id.textAiTipSearch).text = "已保存 · 由 AI 生成"
                }
                SyncManager.syncAsync(applicationContext, "change")
            }
            Toast.makeText(this, if (ok) "收藏成功，可在首页单词本查看"
            else "收藏失败，请重试", Toast.LENGTH_SHORT).show()
        }
    }

    /** 词形变化转成 JSON 字符串存库：[{"label":"复数","word":"..."}] */
    private fun formsToJson(forms: List<WordForms.Form>): String {
        if (forms.isEmpty()) return ""
        val arr = JSONArray()
        for (f in forms) arr.put(JSONObject().put("label", f.label).put("word", f.word))
        return arr.toString()
    }

    private fun updateStar(on: Boolean) {
        imageStar.setImageResource(
            if (on) R.drawable.ic_star_on else R.drawable.ic_star_off
        )
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.fade_in, R.anim.slide_down)
    }

    override fun onDestroy() {
        super.onDestroy()
        lookupJob?.cancel()
        suggestJob?.cancel()
        aiJob?.cancel()
        tts.shutdown()
    }
}

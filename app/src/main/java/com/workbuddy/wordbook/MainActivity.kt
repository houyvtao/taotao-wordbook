package com.workbuddy.wordbook

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton

class MainActivity : AppCompatActivity() {

    private lateinit var db: WordDbHelper
    private lateinit var adapter: WordAdapter
    private lateinit var textCount: TextView
    private lateinit var emptyView: TextView
    private lateinit var tts: TtsPlayer
    private lateinit var drawerLayout: DrawerLayout
    private lateinit var switchFollow: SwitchCompat
    private lateinit var switchDark: SwitchCompat
    private lateinit var rowDark: View
    private lateinit var textDarkHint: TextView
    private lateinit var switchWordMode: SwitchCompat
    /** 显词模式：点单词原地淡入中文，2 秒后淡回 */
    private var wordMode = false
    private var allWords: List<Word> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        UiUtil.applyStatusBarInset(findViewById(R.id.rootMain))

        db = WordDbHelper(this)
        tts = TtsPlayer(this)
        adapter = WordAdapter()

        textCount = findViewById(R.id.textCount)
        emptyView = findViewById(R.id.textEmpty)
        val recyclerView = findViewById<RecyclerView>(R.id.recyclerWords)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        findViewById<FloatingActionButton>(R.id.fabAdd).setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
            overridePendingTransition(R.anim.slide_up, R.anim.fade_out)
        }

        setupDrawer()
        setupBottomNav()
        Updater.check(this, silent = true)
    }

    /** 底部导航：首页高亮；点「我的」进统计页 */
    private fun setupBottomNav() {
        UiUtil.tintBottomNav(this, homeSelected = true)
        findViewById<View>(R.id.navHome).setOnClickListener { /* 已在首页 */ }
        findViewById<View>(R.id.navMine).setOnClickListener {
            startActivity(Intent(this, StatsActivity::class.java))
            // 首页 ↔ 我的：直接切换，不要渐变/滑动动画
            overridePendingTransition(0, 0)
        }
    }

    /** 左上角按钮拉出的左侧抽屉：外观 / 学习 / 更多 */
    private fun setupDrawer() {
        drawerLayout = findViewById(R.id.drawerLayout)
        val panel = findViewById<View>(R.id.drawerPanel)
        UiUtil.applyStatusBarInset(panel)

        // 抽屉占屏幕约 4/5 宽，右边留一条空白当遮罩，点一下收起
        val panelWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()
        panel.layoutParams = panel.layoutParams.also { it.width = panelWidth }

        // 拉开时内容轻轻右移，有层次感
        val root = findViewById<View>(R.id.rootMain)
        val shift = 18 * resources.displayMetrics.density
        drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                root.translationX = shift * slideOffset
            }

            override fun onDrawerClosed(drawerView: View) {
                root.translationX = 0f
            }
        })

        findViewById<View>(R.id.btnMenu).setOnClickListener {
            if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                drawerLayout.closeDrawer(GravityCompat.START)
            } else {
                drawerLayout.openDrawer(GravityCompat.START)
            }
        }

        switchFollow = findViewById(R.id.switchFollow)
        switchDark = findViewById(R.id.switchDark)
        rowDark = findViewById(R.id.rowDark)
        textDarkHint = findViewById(R.id.textDarkHint)

        val follow = ThemePref.isFollowSystem(this)
        switchFollow.isChecked = follow
        switchDark.isChecked = if (follow) ThemePref.isNightNow(this) else ThemePref.isDark(this)
        syncDarkRowState(follow)

        switchFollow.setOnCheckedChangeListener { _, checked ->
            syncDarkRowState(checked)
            ThemePref.setFollowSystem(this, checked)   // 会触发界面重建，颜色立即生效
        }
        switchDark.setOnCheckedChangeListener { _, checked ->
            if (!switchFollow.isChecked) ThemePref.setDark(this, checked)
        }
        // 点整行也能切换，不用非得点到那个小开关
        findViewById<View>(R.id.rowFollow).setOnClickListener {
            switchFollow.isChecked = !switchFollow.isChecked
        }
        rowDark.setOnClickListener {
            if (switchDark.isEnabled) switchDark.isChecked = !switchDark.isChecked
        }

        // 显词模式：点单词原地淡入中文，2 秒后淡回
        switchWordMode = findViewById(R.id.switchWordMode)
        wordMode = StudyPref.isWordMode(this)
        switchWordMode.isChecked = wordMode
        switchWordMode.setOnCheckedChangeListener { _, checked ->
            wordMode = checked
            StudyPref.setWordMode(this, checked)
            refreshList()
        }
        findViewById<View>(R.id.rowWordMode).setOnClickListener {
            switchWordMode.isChecked = !switchWordMode.isChecked
        }

        findViewById<View>(R.id.rowUpdate).setOnClickListener {
            drawerLayout.closeDrawers()
            Updater.check(this, silent = false)
        }
        findViewById<View>(R.id.rowAbout).setOnClickListener { showAbout() }

        // 云同步：点一下弹出坚果云账号设置 / 立即同步
        findViewById<View>(R.id.rowSync).setOnClickListener {
            drawerLayout.closeDrawers()
            // 同步完成回调在主线程：列表和抽屉状态一起刷新（电脑端删掉的词立刻消失）
            SyncManager.showConfigDialog(this) {
                if (isFinishing || isDestroyed) return@showConfigDialog
                refreshList()
                updateSyncHint()
            }
        }
        updateSyncHint()

        findViewById<TextView>(R.id.textDrawerVersion).text =
            "涛涛单词 v${versionName()}"
    }

    private fun updateSyncHint() {
        val hint = findViewById<TextView>(R.id.textSyncHint) ?: return
        hint.text = SyncManager.statusText(this)
    }

    /** 跟随系统时，手动深色开关置灰 */
    private fun syncDarkRowState(follow: Boolean) {
        switchDark.isEnabled = !follow
        rowDark.alpha = if (follow) 0.45f else 1f
        textDarkHint.text =
            if (follow) "当前跟随系统，手机关闭深色时自动变亮" else "晚上看更不刺眼"
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
    } catch (e: Exception) {
        "1.0"
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("涛涛单词")
            .setMessage(
                "版本 v${versionName()}\n\n" +
                        "一个干干净净的单词本：查词、收藏、复习，没有广告和多余的东西。\n\n" +
                        "查词数据来自在线词典，发音为真人录音，断网时自动改用系统语音。\n" +
                        "单词默认存在这台手机上；在左侧抽屉「云同步」里填坚果云账号后，会和电脑端的涛涛单词自动合并同步。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshList()
        updateSyncHint()
        // 回首页顺手和电脑端对一次；同步完如果列表有变化自动刷新
        SyncManager.syncAsync(this, "auto") { _, _ ->
            if (isFinishing || isDestroyed) return@syncAsync
            refreshList()
            updateSyncHint()
        }
    }

    private fun refreshList() {
        allWords = db.getAll()
        adapter.submit(allWords)
        emptyView.visibility = if (allWords.isEmpty()) View.VISIBLE else View.GONE
        textCount.text = if (wordMode)
            "共 ${allWords.size} 个单词 · 显词模式：点单词发音并闪现中文，长按可删除"
        else
            "共 ${allWords.size} 个单词 · 点击查看详情，长按可删除"
    }

    /**
     * 显词模式：点一下英文，中文就在原位淡入（卡片大小、行高都不动），
     * 停留约 1.4 秒后中文开始变暗淡出，英文再淡回来，总时长 2 秒左右。
     */
    private fun revealMeaning(vh: WordAdapter.VH) {
        if (vh.busy) return
        vh.busy = true
        vh.textWord.animate().cancel()
        vh.textMeaning.animate().cancel()

        vh.textWord.animate().alpha(0f).setDuration(110).withEndAction {
            vh.textWord.visibility = View.INVISIBLE
            vh.textMeaning.visibility = View.VISIBLE
            vh.textMeaning.alpha = 0f
            vh.textMeaning.animate().alpha(1f).setDuration(150).withEndAction {
                val back = Runnable { fadeBackToWord(vh) }
                vh.resetRunnable = back
                vh.itemView.postDelayed(back, 1400)
            }.start()
        }.start()
    }

    /** 中文慢慢变暗消失，英文淡回来 */
    private fun fadeBackToWord(vh: WordAdapter.VH) {
        vh.resetRunnable = null
        vh.textMeaning.animate().alpha(0f).setDuration(320).withEndAction {
            vh.textMeaning.visibility = View.GONE
            vh.textMeaning.alpha = 1f
            vh.textWord.visibility = View.VISIBLE
            vh.textWord.alpha = 0f
            vh.textWord.animate().alpha(1f).setDuration(180).withEndAction {
                vh.busy = false
            }.start()
        }.start()
    }

    /**
     * 卡片上只留最常见的一两个词性、两三个义项。
     * 词典原始释义有 5 行，直接铺开会一下蹦出一大片，很突兀。
     */
    private fun briefMeaning(meaning: String): String {
        val lines = meaning.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return "暂无中文释义"

        val sb = StringBuilder()
        var count = 0
        for (line in lines) {
            val m = Regex("^([a-zA-Z]{1,4}\\.)\\s*").find(line)
            val pos = m?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val body = if (m != null) line.substring(m.range.last + 1) else line
            val senses = body.split("；", ";").map { it.trim().removeSuffix("…") }
                .filter { it.isNotEmpty() }
                .map { raw ->
                    // 短语常是「核心意思：详细解释」，卡片上只留冒号前的核心意思
                    val cut = raw.indexOf('：').takeIf { it > 0 } ?: raw.indexOf(':').takeIf { it > 0 }
                    val core = if (cut != null) raw.substring(0, cut).trim() else raw
                    core.ifEmpty { raw }
                }
            for (s in senses) {
                if (count >= 3 || sb.length >= 20) break
                if (sb.isEmpty()) {
                    if (pos.isNotEmpty()) sb.append(pos).append(' ')
                    sb.append(s)
                } else {
                    sb.append('；').append(s)
                }
                count++
            }
            if (count >= 3 || sb.length >= 20) break
        }

        var text = sb.toString().trim()
        if (text.isEmpty()) return "暂无中文释义"
        if (text.length > 20) text = text.substring(0, 20).trimEnd('；', '，', ' ') + "…"
        return text
    }

    private fun openDetail(word: Word) {
        val intent = Intent(this, WordDetailActivity::class.java)
        intent.putExtra("word", word.word)
        startActivity(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        tts.shutdown()
    }

    inner class WordAdapter : RecyclerView.Adapter<WordAdapter.VH>() {

        private val items = mutableListOf<Word>()

        fun submit(list: List<Word>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_word, parent, false)
            return VH(view)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val w = items[position]
            holder.reset()
            holder.textWord.text = w.word
            holder.textMeaning.text = briefMeaning(w.meaning)
            holder.itemView.setOnClickListener {
                if (wordMode) {
                    revealMeaning(holder)   // 原地淡入中文
                    tts.speak(w.word)       // 同时发声，两个动作一起触发
                    StatsStore.markStudied(this@MainActivity, w.word)
                } else openDetail(w)
            }
            holder.imageSpeak.setOnClickListener { tts.speak(w.word) }
            holder.itemView.setOnLongClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("删除单词")
                    .setMessage("确定要删除 \"${w.word}\" 吗？")
                    .setPositiveButton("删除") { _, _ ->
                        AiHelper.forget(w.word)
                        // 先等数据库真正删完，再刷新列表，避免删了半天列表里还挂着
                        Thread {
                            db.delete(w.id)
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                refreshList()
                                updateSyncHint()
                                Toast.makeText(this@MainActivity, "已删除", Toast.LENGTH_SHORT).show()
                            }
                            // 把删除同步给电脑端；同步回来如果还有别的变化再刷一次
                            SyncManager.syncAsync(applicationContext, "change") { _, _ ->
                                if (isFinishing || isDestroyed) return@syncAsync
                                refreshList()
                                updateSyncHint()
                            }
                        }.start()
                    }
                    .setNegativeButton("取消", null)
                    .show()
                true
            }
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val textWord: TextView = view.findViewById(R.id.textWord)
            val textMeaning: TextView = view.findViewById(R.id.textMeaning)
            val imageSpeak: ImageView = view.findViewById(R.id.imageSpeak)

            var busy = false
            var resetRunnable: Runnable? = null

            /** 单元格被复用时复位，避免残留"显示中文"的状态 */
            fun reset() {
                resetRunnable?.let { itemView.removeCallbacks(it) }
                resetRunnable = null
                busy = false
                textWord.animate().cancel()
                textMeaning.animate().cancel()
                textWord.alpha = 1f
                textWord.visibility = View.VISIBLE
                textMeaning.alpha = 1f
                textMeaning.visibility = View.GONE
            }
        }
    }
}

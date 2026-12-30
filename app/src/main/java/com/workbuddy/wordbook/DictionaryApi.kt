package com.workbuddy.wordbook

import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 联网查词典（v1.6）：
 * 主通道 —— 有道词典接口（国内服务器，一次请求返回音标/中文释义/双语例句/词形/近义词，约 0.3 秒）
 * 兜底通道 —— Free Dictionary + Tatoeba + Datamuse + MyMemory（主通道失败时启用，保证查得到）
 * 另有内存缓存，同一会话内重复查同一个词直接返回。
 */
object DictionaryApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    /** 会话内缓存，最多 120 个词，避免重复联网 */
    private val cache = object : LruCache<String, Entry>(120) {}

    data class Entry(
        val phonetic: String,
        val englishDef: String,
        val chineseDef: String,
        val example: String,
        val exampleZh: String,
        val synonyms: List<String>,
        val posTags: Set<String>,
        val forms: List<WordForms.Form> = emptyList()
    )

    suspend fun lookup(word: String): Entry {
        val key = normalize(word)
        cache.get(key)?.let { return it }

        val youdao = fetchYoudao(word)
        if (youdao != null) {
            cache.put(key, youdao)
            return youdao
        }
        val fallback = lookupFallback(word)
        cache.put(key, fallback)
        return fallback
    }

    private fun normalize(word: String) = word.trim().lowercase()

    /** 联想词：输入前缀 → 候选单词 + 中文提示（在线），失败返回空列表由调用方用本地词兜底 */
    suspend fun suggest(prefix: String, limit: Int = 10): List<Suggestion> =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://dict.youdao.com/suggest?num=$limit&ver=3.0" +
                        "&doctype=json&cache=false&le=en&q=" +
                        URLEncoder.encode(prefix.trim(), "UTF-8")
                val body = client.newCall(
                    Request.Builder().url(url).header("User-Agent", ua).build()
                ).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyList()
                    resp.body?.string() ?: return@withContext emptyList()
                }
                val entries = JSONObject(body)
                    .optJSONObject("data")?.optJSONArray("entries") ?: return@withContext emptyList()
                val out = mutableListOf<Suggestion>()
                val seen = mutableSetOf<String>()
                val p = prefix.trim().lowercase()
                for (i in 0 until entries.length()) {
                    val o = entries.optJSONObject(i) ?: continue
                    val w = o.optString("entry", "").trim()
                    if (w.isBlank() || !w.lowercase().startsWith(p)) continue
                    if (!seen.add(w.lowercase())) continue
                    var ex = o.optString("explain", "")
                        .replace(Regex("<[^>]+>"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (ex.length > 46) ex = ex.substring(0, 46).trimEnd() + "…"
                    out.add(Suggestion(w, ex))
                    if (out.size >= limit) break
                }
                out
            } catch (e: Exception) {
                emptyList()
            }
        }

    data class Suggestion(val word: String, val explain: String)

    /** 中文查英文的候选词：英文单词/短语 + 它对应的中文词条 */
    data class ZhWord(val word: String, val zh: String)

    /**
     * 中文 → 英文：用有道 suggest 的中文词条表，取出「解释 → explain; account for; make clear…」
     * 这样的英文对应词，按常用度排序，去重后返回。
     */
    suspend fun suggestEnglish(query: String, limit: Int = 18): List<ZhWord> =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://dict.youdao.com/suggest?num=10&ver=3.0" +
                        "&doctype=json&cache=false&le=zh&q=" +
                        URLEncoder.encode(query.trim(), "UTF-8")
                val body = client.newCall(
                    Request.Builder().url(url).header("User-Agent", ua).build()
                ).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyList()
                    resp.body?.string() ?: return@withContext emptyList()
                }
                val entries = JSONObject(body)
                    .optJSONObject("data")?.optJSONArray("entries")
                    ?: return@withContext emptyList()
                val out = mutableListOf<ZhWord>()
                val seen = mutableSetOf<String>()
                val english = Regex("^[A-Za-z][A-Za-z'\\- ]*$")
                for (i in 0 until entries.length()) {
                    val o = entries.optJSONObject(i) ?: continue
                    val zh = o.optString("entry", "").trim()
                    val ex = o.optString("explain", "").trim()
                    if (zh.isEmpty() || ex.isEmpty()) continue
                    for (token in ex.split(Regex("[;；]"))) {
                        var w = token.trim().trimEnd('.', '…').trim()
                        if (w.isEmpty()) continue
                        // 去掉 sth / sb 之类的占位符，避免出现 "give up doing sth"
                        if (Regex("\\b(sth|sb|one's)\\b", RegexOption.IGNORE_CASE).containsMatchIn(w)) continue
                        if (!english.matches(w)) continue
                        if (w.length > 32 || w.split(" ").size > 4) continue
                        if (!seen.add(w.lowercase())) continue
                        out.add(ZhWord(w, zh))
                        if (out.size >= limit) return@withContext out
                    }
                }
                out
            } catch (e: Exception) {
                emptyList()
            }
        }

    // ============================ 主通道：有道 ============================

    private suspend fun fetchYoudao(word: String): Entry? = withContext(Dispatchers.IO) {
        try {
            val url = "https://dict.youdao.com/jsonapi?q=" + URLEncoder.encode(word, "UTF-8")
            val body = client.newCall(
                Request.Builder().url(url).header("User-Agent", ua).build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body?.string() ?: return@withContext null
            }
            val json = JSONObject(body)

            val ecWord = firstObj(json.optJSONObject("ec")?.optJSONArray("word"))
            val simpleWord = firstObj(json.optJSONObject("simple")?.optJSONArray("word"))

            // 音标：优先美音，其次英音
            var phonetic = ""
            val us = ecWord?.optString("usphone", "") ?: ""
            val uk = ecWord?.optString("ukphone", "") ?: ""
            phonetic = when {
                us.isNotBlank() -> "/$us/"
                uk.isNotBlank() -> "/$uk/"
                else -> {
                    val su = simpleWord?.optString("usphone", "") ?: ""
                    val sk = simpleWord?.optString("ukphone", "") ?: ""
                    if (su.isNotBlank()) "/$su/" else if (sk.isNotBlank()) "/$sk/" else ""
                }
            }

            // 中文释义：trs[].tr[].l.i[]
            val meaningLines = mutableListOf<String>()
            val posTags = mutableSetOf<String>()
            val trs = ecWord?.optJSONArray("trs")
            if (trs != null) {
                for (i in 0 until minOf(trs.length(), 5)) {
                    val tr = trs.optJSONObject(i)?.optJSONArray("tr") ?: continue
                    val j0 = tr.optJSONObject(0) ?: continue
                    val l = j0.optJSONObject("l") ?: continue
                    val ii = l.optJSONArray("i") ?: continue
                    if (ii.length() == 0) continue
                    val line = trimMeaning(ii.optString(0, ""))
                    if (line.isBlank()) continue
                    meaningLines.add(line)
                    tagOf(line)?.let { posTags.add(it) }
                }
            }
            val chineseDef = meaningLines.joinToString("\n")

            // 双语例句：取第一条有翻译的短句
            var example = ""
            var exampleZh = ""
            val pairs = json.optJSONObject("blng_sents_part")?.optJSONArray("sentence-pair")
            if (pairs != null) {
                for (i in 0 until pairs.length()) {
                    val p = pairs.optJSONObject(i) ?: continue
                    val en = p.optString("sentence", "")
                        .replace(Regex("<[^>]+>"), "").trim()
                    val zh = p.optString("sentence-translation", "").trim()
                    if (en.isBlank()) continue
                    example = en
                    exampleZh = zh
                    if (en.length <= 110 && zh.isNotBlank()) break
                }
            }

            // 近义词
            val synonyms = mutableListOf<String>()
            val synos = json.optJSONObject("syno")?.optJSONArray("synos")
            if (synos != null) {
                for (i in 0 until synos.length()) {
                    val ws = synos.optJSONObject(i)?.optJSONObject("syno")?.optJSONArray("ws")
                    if (ws == null) continue
                    for (k in 0 until ws.length()) {
                        val w = ws.optJSONObject(k)?.optString("w", "") ?: ""
                        if (w.isNotBlank() && !w.contains(" ") && w.lowercase() != normalize(word)
                            && !synonyms.contains(w)
                        ) {
                            synonyms.add(w)
                        }
                    }
                }
            }

            // 词形变化（词典权威数据）
            val forms = mutableListOf<WordForms.Form>()
            val wfs = ecWord?.optJSONArray("wfs")
            if (wfs != null) {
                for (i in 0 until wfs.length()) {
                    val wf = wfs.optJSONObject(i)?.optJSONObject("wf") ?: continue
                    val name = wf.optString("name", "")
                    val value = wf.optString("value", "")
                    if (name.isNotBlank() && value.isNotBlank()) {
                        forms.add(WordForms.Form(name, value))
                    }
                }
            }

            if (phonetic.isBlank() && chineseDef.isBlank()) return@withContext null

            Entry(
                phonetic = phonetic,
                englishDef = "",
                chineseDef = chineseDef,
                example = example,
                exampleZh = exampleZh,
                synonyms = synonyms.take(8),
                posTags = posTags,
                forms = forms
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun firstObj(arr: JSONArray?): JSONObject? =
        if (arr != null && arr.length() > 0) arr.optJSONObject(0) else null

    /** 释义压缩：去掉多余空白，过长时截断 */
    private fun trimMeaning(raw: String): String {
        val s = raw.replace(Regex("<[^>]+>"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (s.length > 90) s.substring(0, 90).trimEnd() + "…" else s
    }

    /** 从释义行前缀识别词性，供本地词形推算使用 */
    private fun tagOf(line: String): String? = when {
        line.startsWith("n.") -> "noun"
        line.startsWith("v.") || line.startsWith("vt.") || line.startsWith("vi.") -> "verb"
        line.startsWith("adj.") -> "adjective"
        line.startsWith("adv.") -> "adverb"
        else -> null
    }

    // ============================ 兜底通道：原有海外接口 ============================

    private suspend fun lookupFallback(word: String): Entry {
        val english = fetchEnglish(word)
        val chinese = translate(word)
        val dictExample = english?.example ?: ""
        val example = if (dictExample.isNotBlank()) dictExample
        else withContext(Dispatchers.IO) { fetchTatoebaExample(word) } ?: ""
        val exampleZh = if (example.isNotBlank()) translate(example) ?: "" else ""
        val synonyms = fetchSynonyms(word)
        return Entry(
            phonetic = english?.phonetic ?: "",
            englishDef = english?.definition ?: "",
            chineseDef = chinese ?: "",
            example = example,
            exampleZh = exampleZh,
            synonyms = synonyms,
            posTags = english?.posTags ?: emptySet()
        )
    }

    /** 词典原始结果 */
    private data class EnglishResult(
        val phonetic: String,
        val definition: String,
        val example: String,
        val posTags: Set<String>
    )

    /** 返回词典结果或 null */
    private suspend fun fetchEnglish(word: String): EnglishResult? =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://api.dictionaryapi.dev/api/v2/entries/en/" +
                        URLEncoder.encode(word, "UTF-8")
                val body = client.newCall(Request.Builder().url(url).build())
                    .execute().use { resp ->
                        if (!resp.isSuccessful) return@withContext null
                        resp.body?.string() ?: return@withContext null
                    }
                val arr = JSONArray(body)
                if (arr.length() == 0) return@withContext null

                val posSet = mutableSetOf<String>()
                var phonetic = ""
                var def = ""
                var example = ""

                for (e in 0 until arr.length()) {
                    val entry = arr.getJSONObject(e)
                    if (phonetic.isBlank()) phonetic = entry.optString("phonetic", "")
                    val phonetics = entry.optJSONArray("phonetics") ?: JSONArray()
                    if (phonetic.isBlank()) {
                        for (i in 0 until phonetics.length()) {
                            val t = phonetics.getJSONObject(i).optString("text", "")
                            if (t.isNotBlank()) { phonetic = t; break }
                        }
                    }
                    val meanings = entry.optJSONArray("meanings") ?: JSONArray()
                    for (i in 0 until meanings.length()) {
                        val m = meanings.getJSONObject(i)
                        val pos = m.optString("partOfSpeech", "")
                        if (pos.isNotBlank()) posSet.add(pos)
                        if (def.isBlank()) {
                            val defs = m.optJSONArray("definitions") ?: JSONArray()
                            if (defs.length() > 0) {
                                val d0 = defs.getJSONObject(0)
                                val text = d0.optString("definition", "")
                                if (text.isNotBlank()) {
                                    def = if (pos.isNotBlank()) "$pos. $text" else text
                                    example = d0.optString("example", "")
                                }
                            }
                        }
                    }
                }
                if (phonetic.isBlank() && def.isBlank() && posSet.isEmpty()) null
                else EnglishResult(phonetic, def, example, posSet)
            } catch (e: Exception) {
                null
            }
        }

    /** Tatoeba 例句库兜底：找一条包含该词的短例句 */
    private fun fetchTatoebaExample(word: String): String? {
        return try {
            val w = word.trim().lowercase()
            if (w.contains(" ")) return null
            val url = "https://api.tatoeba.org/unstable/sentences?lang=eng" +
                    "&q=" + URLEncoder.encode(w, "UTF-8") +
                    "&sort=relevance&limit=10"
            val body = client.newCall(Request.Builder().url(url).build())
                .execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    resp.body?.string() ?: return null
                }
            val data = JSONObject(body).optJSONArray("data") ?: return null
            var best: String? = null
            for (i in 0 until data.length()) {
                val text = data.getJSONObject(i).optString("text", "")
                val lower = text.lowercase()
                val ok = text.isNotBlank() && text.length <= 110 &&
                        lower.split(Regex("[^a-z']")).contains(w)
                if (ok) {
                    if (best == null || text.length < best!!.length) best = text
                }
            }
            best
        } catch (e: Exception) {
            null
        }
    }

    /** Datamuse 近义词，最多 8 个 */
    private suspend fun fetchSynonyms(word: String): List<String> =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://api.datamuse.com/words?rel_syn=" +
                        URLEncoder.encode(word, "UTF-8") + "&max=8"
                val body = client.newCall(Request.Builder().url(url).build())
                    .execute().use { resp ->
                        if (!resp.isSuccessful) return@withContext emptyList()
                        resp.body?.string() ?: return@withContext emptyList()
                    }
                val arr = JSONArray(body)
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val w = arr.getJSONObject(i).optString("word", "")
                    if (w.isNotBlank() && !w.contains(" ")) list.add(w)
                }
                list
            } catch (e: Exception) {
                emptyList()
            }
        }

    /** 英译中，失败返回 null */
    suspend fun translate(text: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://api.mymemory.translated.net/get?q=" +
                        URLEncoder.encode(text, "UTF-8") + "&langpair=en|zh-CN"
                val body = client.newCall(Request.Builder().url(url).build())
                    .execute().use { resp ->
                        if (!resp.isSuccessful) return@withContext null
                        resp.body?.string() ?: return@withContext null
                    }
                val json = JSONObject(body)
                val translated = json.optJSONObject("responseData")
                    ?.optString("translatedText", "") ?: ""
                if (translated.isNotBlank() &&
                    !translated.contains("MYMEMORY WARNING", ignoreCase = true)) {
                    translated
                } else null
            } catch (e: Exception) {
                null
            }
        }
}

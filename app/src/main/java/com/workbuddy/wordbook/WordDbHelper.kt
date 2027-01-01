package com.workbuddy.wordbook

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Word(
    val id: Long,
    val word: String,
    val phonetic: String,
    val meaning: String,
    val example: String,
    val exampleZh: String,
    val synonyms: String,
    val createdAt: Long,
    /** AI 讲解，跟着单词一起保存，删词时一并清除 */
    val aiNote: String = "",
    /** 词形变化（JSON 数组：[{label, word}]），空串表示没存过，详情页按释义现场推算 */
    val forms: String = "",
    /** 最后修改时间（毫秒），云同步时比大小定胜负 */
    val updatedAt: Long = createdAt,
    /** 软删除墓碑：本地列表不再显示，等云同步把删除传给另一端 */
    val deleted: Boolean = false,
    val deletedAt: Long = 0L
)

class WordDbHelper(context: Context) :
    SQLiteOpenHelper(context, "wordbook.db", null, 5) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE words(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                word TEXT NOT NULL,
                phonetic TEXT NOT NULL DEFAULT '',
                meaning TEXT NOT NULL DEFAULT '',
                example TEXT NOT NULL DEFAULT '',
                example_zh TEXT NOT NULL DEFAULT '',
                synonyms TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                ai_note TEXT NOT NULL DEFAULT '',
                forms TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                deleted_at INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE UNIQUE INDEX idx_words_word ON words(word)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE words ADD COLUMN example TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE words ADD COLUMN example_zh TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE words ADD COLUMN synonyms TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE words ADD COLUMN ai_note TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE words ADD COLUMN forms TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE words ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE words ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE words ADD COLUMN deleted_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE words SET updated_at = created_at WHERE updated_at = 0")
        }
    }

    fun insert(
        word: String, phonetic: String, meaning: String,
        example: String, exampleZh: String, synonyms: String,
        aiNote: String = "", forms: String = ""
    ): Boolean {
        val w = word.trim()
        if (w.isEmpty()) return false
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("word", w)
            put("phonetic", phonetic)
            put("meaning", meaning)
            put("example", example)
            put("example_zh", exampleZh)
            put("synonyms", synonyms)
            put("created_at", now)
            put("updated_at", now)
            put("ai_note", aiNote)
            put("forms", forms)
            put("deleted", 0)
            put("deleted_at", 0)
        }
        return try {
            val existing = getByWordAny(w)
            when {
                existing == null -> writableDatabase.insertOrThrow("words", null, values) != -1L
                // 之前删掉（墓碑还在）的词重新收藏：复活旧行，唯一索引不允许再插一行
                existing.deleted -> {
                    // 墓碑的 created_at 是旧时间，重新收藏要按新时间算
                    writableDatabase.update("words", values, "id = ?", arrayOf(existing.id.toString())) > 0
                }
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }

    /** 删词：软删除，只写墓碑（清空内容），等云同步把删除传到另一端 */
    fun delete(id: Long) {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("deleted", 1)
            put("deleted_at", now)
            put("updated_at", now)
            put("phonetic", "")
            put("meaning", "")
            put("example", "")
            put("example_zh", "")
            put("synonyms", "")
            put("forms", "")
            put("ai_note", "")
        }
        writableDatabase.update("words", values, "id = ?", arrayOf(id.toString()))
    }

    /** 保存 AI 讲解（跟着单词走，删除单词时一并清掉），同时刷新修改时间供云同步 */
    fun saveAiNote(word: String, note: String) {
        val values = ContentValues().apply {
            put("ai_note", note)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update(
            "words", values, "word = ? COLLATE NOCASE AND deleted = 0", arrayOf(word)
        )
    }

    fun contains(word: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM words WHERE word = ? COLLATE NOCASE AND deleted = 0 LIMIT 1",
            arrayOf(word)
        ).use { it.count > 0 }

    fun getByWord(word: String): Word? =
        readableDatabase.rawQuery(
            "SELECT $COLS FROM words WHERE word = ? COLLATE NOCASE AND deleted = 0 LIMIT 1",
            arrayOf(word)
        ).use { cursor -> if (cursor.moveToFirst()) read(cursor) else null }

    /** 不区分是否已删：查墓碑用（重新收藏、同步合并） */
    fun getByWordAny(word: String): Word? =
        readableDatabase.rawQuery(
            "SELECT $COLS FROM words WHERE word = ? COLLATE NOCASE LIMIT 1",
            arrayOf(word)
        ).use { cursor -> if (cursor.moveToFirst()) read(cursor) else null }

    /** 按前缀搜单词本里的词，供断网时联想兜底 */
    fun searchPrefix(prefix: String, limit: Int = 10): List<Word> {
        val p = prefix.trim()
        if (p.isEmpty()) return emptyList()
        val list = mutableListOf<Word>()
        readableDatabase.rawQuery(
            "SELECT $COLS FROM words WHERE word LIKE ? AND deleted = 0 " +
                    "ORDER BY length(word), word LIMIT $limit",
            arrayOf("$p%")
        ).use { cursor ->
            while (cursor.moveToNext()) list.add(read(cursor))
        }
        return list
    }

    fun getAll(): List<Word> {
        val list = mutableListOf<Word>()
        readableDatabase.rawQuery(
            "SELECT $COLS FROM words WHERE deleted = 0 ORDER BY created_at DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) list.add(read(cursor))
        }
        return list
    }

    /** 云同步用：连墓碑一起导出 */
    fun allForSync(): List<Word> {
        val list = mutableListOf<Word>()
        readableDatabase.rawQuery("SELECT $COLS FROM words", null).use { cursor ->
            while (cursor.moveToNext()) list.add(read(cursor))
        }
        return list
    }

    /** 云同步用：按词条写入合并结果（有则更新，无则插入） */
    fun upsertSyncWord(sw: SyncWord) {
        val w = sw.word.trim()
        if (w.isEmpty()) return
        val values = ContentValues().apply {
            put("word", w)
            put("phonetic", sw.phonetic)
            put("meaning", sw.meaning)
            put("example", sw.example)
            put("example_zh", sw.exampleZh)
            put("synonyms", sw.synonyms)
            put("forms", sw.forms)
            put("ai_note", sw.aiNote)
            put("created_at", sw.createdAt)
            put("updated_at", sw.updatedAt)
            put("deleted", if (sw.deleted) 1 else 0)
            put("deleted_at", sw.deletedAt)
        }
        try {
            val existing = getByWordAny(w)
            when {
                existing == null -> writableDatabase.insert("words", null, values)
                existing.deleted == sw.deleted && existing.updatedAt == sw.updatedAt &&
                        existing.word == w && existing.aiNote == sw.aiNote &&
                        existing.phonetic == sw.phonetic && existing.meaning == sw.meaning &&
                        existing.example == sw.example && existing.exampleZh == sw.exampleZh &&
                        existing.synonyms == sw.synonyms && existing.forms == sw.forms &&
                        existing.createdAt == sw.createdAt && existing.deletedAt == sw.deletedAt -> {
                    // 一模一样，不用写库
                }
                else -> writableDatabase.update("words", values, "id = ?", arrayOf(existing.id.toString()))
            }
        } catch (e: Exception) {
            // 极端情况（库里已有大小写不同的重复行）忽略单条失败，不影响整体同步
        }
    }

    private fun read(cursor: Cursor): Word = Word(
        id = cursor.getLong(0),
        word = cursor.getString(1),
        phonetic = cursor.getString(2),
        meaning = cursor.getString(3),
        example = cursor.getString(4),
        exampleZh = cursor.getString(5),
        synonyms = cursor.getString(6),
        createdAt = cursor.getLong(7),
        aiNote = cursor.getString(8),
        forms = cursor.getString(9),
        updatedAt = cursor.getLong(10),
        deleted = cursor.getInt(11) != 0,
        deletedAt = cursor.getLong(12)
    )

    companion object {
        private const val COLS =
            "id, word, phonetic, meaning, example, example_zh, synonyms, created_at, ai_note, " +
                    "forms, updated_at, deleted, deleted_at"
    }
}

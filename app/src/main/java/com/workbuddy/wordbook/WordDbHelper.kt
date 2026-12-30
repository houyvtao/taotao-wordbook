package com.workbuddy.wordbook

import android.content.ContentValues
import android.content.Context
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
    /** DeepSeek AI 讲解，跟着单词一起保存，删词时一并清除 */
    val aiNote: String = ""
)

class WordDbHelper(context: Context) :
    SQLiteOpenHelper(context, "wordbook.db", null, 4) {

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
                ai_note TEXT NOT NULL DEFAULT ''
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
    }

    fun insert(word: String, phonetic: String, meaning: String,
               example: String, exampleZh: String, synonyms: String,
               aiNote: String = ""): Boolean {
        val values = ContentValues().apply {
            put("word", word)
            put("phonetic", phonetic)
            put("meaning", meaning)
            put("example", example)
            put("example_zh", exampleZh)
            put("synonyms", synonyms)
            put("created_at", System.currentTimeMillis())
            put("ai_note", aiNote)
        }
        return try {
            writableDatabase.insertOrThrow("words", null, values) != -1L
        } catch (e: Exception) {
            false
        }
    }

    fun delete(id: Long) {
        writableDatabase.delete("words", "id = ?", arrayOf(id.toString()))
    }

    /** 保存 DeepSeek AI 讲解（跟着单词走，删除单词时一并清掉） */
    fun saveAiNote(word: String, note: String) {
        val values = ContentValues().apply { put("ai_note", note) }
        writableDatabase.update(
            "words", values, "word = ? COLLATE NOCASE", arrayOf(word)
        )
    }

    fun contains(word: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM words WHERE word = ? COLLATE NOCASE LIMIT 1",
            arrayOf(word)
        ).use { it.count > 0 }

    fun getByWord(word: String): Word? =
        readableDatabase.rawQuery(
            "SELECT id, word, phonetic, meaning, example, example_zh, synonyms, created_at, ai_note " +
                    "FROM words WHERE word = ? COLLATE NOCASE LIMIT 1",
            arrayOf(word)
        ).use { cursor ->
            if (cursor.moveToFirst()) Word(
                id = cursor.getLong(0),
                word = cursor.getString(1),
                phonetic = cursor.getString(2),
                meaning = cursor.getString(3),
                example = cursor.getString(4),
                exampleZh = cursor.getString(5),
                synonyms = cursor.getString(6),
                createdAt = cursor.getLong(7),
                aiNote = cursor.getString(8)
            ) else null
        }

    /** 按前缀搜单词本里的词，供断网时联想兜底 */
    fun searchPrefix(prefix: String, limit: Int = 10): List<Word> {
        val p = prefix.trim()
        if (p.isEmpty()) return emptyList()
        val list = mutableListOf<Word>()
        readableDatabase.rawQuery(
            "SELECT id, word, phonetic, meaning, example, example_zh, synonyms, created_at, ai_note " +
                    "FROM words WHERE word LIKE ? ORDER BY length(word), word LIMIT $limit",
            arrayOf("$p%")
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    Word(
                        id = cursor.getLong(0),
                        word = cursor.getString(1),
                        phonetic = cursor.getString(2),
                        meaning = cursor.getString(3),
                        example = cursor.getString(4),
                        exampleZh = cursor.getString(5),
                        synonyms = cursor.getString(6),
                        createdAt = cursor.getLong(7),
                        aiNote = cursor.getString(8)
                    )
                )
            }
        }
        return list
    }

    fun getAll(): List<Word> {
        val list = mutableListOf<Word>()
        readableDatabase.rawQuery(
            "SELECT id, word, phonetic, meaning, example, example_zh, synonyms, created_at, ai_note " +
                    "FROM words ORDER BY created_at DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    Word(
                        id = cursor.getLong(0),
                        word = cursor.getString(1),
                        phonetic = cursor.getString(2),
                        meaning = cursor.getString(3),
                        example = cursor.getString(4),
                        exampleZh = cursor.getString(5),
                        synonyms = cursor.getString(6),
                        createdAt = cursor.getLong(7),
                        aiNote = cursor.getString(8)
                    )
                )
            }
        }
        return list
    }
}

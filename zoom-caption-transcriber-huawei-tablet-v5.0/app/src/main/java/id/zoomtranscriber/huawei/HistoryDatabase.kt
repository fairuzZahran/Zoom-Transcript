package id.zoomtranscriber.huawei

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SessionRecord(
    val id: Long,
    val title: String,
    val createdAt: String,
    val updatedAt: String,
    val itemCount: Int,
    val wordCount: Int
)

data class CaptionItem(
    val id: Long,
    val sessionId: Long,
    var speaker: String,
    var initials: String,
    var text: String,
    val timestamp: String,
    var createdAt: Double
)

data class CaptureRect(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int
)

/**
 * Penyimpanan SQLite lokal untuk seluruh sesi meeting, item caption, dan koordinat kotak OCR.
 * - Thread-safe dengan WAL mode (`enableWriteAheadLogging`) agar baca/pencarian tidak memblokir penulisan.
 * - Foreign keys aktif, terindeks pada `session_id`, transaksi batch (`runInTransaction`),
 *   dan sanitasi wildcard `LIKE ... ESCAPE '\'` untuk mencegah crash `SQLiteException`.
 */
class HistoryDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "caption_history.db", null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_VERSION = 2
        private const val MAX_SEARCH_QUERY_LEN = 128
        private val DATE_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

        fun escapeLikeQuery(raw: String): String {
            return raw.trim()
                .take(MAX_SEARCH_QUERY_LEN)
                .lowercase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
        }
    }

    private val lock = Any()

    private fun nowFormatted(): String = LocalDateTime.now().format(DATE_FMT)
    private fun titleTimeFormatted(): String =
        LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.getDefault()))

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS caption_items (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                speaker TEXT NOT NULL,
                initials TEXT NOT NULL,
                text TEXT NOT NULL,
                timestamp TEXT NOT NULL,
                created_at REAL NOT NULL,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_caption_items_session_id
            ON caption_items(session_id)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_caption_items_session_id
                ON caption_items(session_id)
                """.trimIndent()
            )
        }
    }

    fun <T> runInTransaction(block: () -> T): T {
        synchronized(lock) {
            val db = writableDatabase
            db.beginTransactionNonExclusive()
            try {
                val res = block()
                db.setTransactionSuccessful()
                return res
            } finally {
                db.endTransaction()
            }
        }
    }

    fun saveCaptureRect(rect: CaptureRect) {
        synchronized(lock) {
            val json = JSONObject().apply {
                put("x", rect.x)
                put("y", rect.y)
                put("w", rect.w)
                put("h", rect.h)
            }.toString()
            val cv = ContentValues().apply {
                put("key", "capture_rect")
                put("value", json)
            }
            writableDatabase.insertWithOnConflict("settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun getCaptureRect(defaultRect: CaptureRect): CaptureRect {
        synchronized(lock) {
            readableDatabase.rawQuery(
                "SELECT value FROM settings WHERE key = ?",
                arrayOf("capture_rect")
            ).use { cur ->
                if (cur.moveToFirst()) {
                    return try {
                        val obj = JSONObject(cur.getString(0))
                        CaptureRect(
                            x = obj.optInt("x", defaultRect.x),
                            y = obj.optInt("y", defaultRect.y),
                            w = obj.optInt("w", defaultRect.w),
                            h = obj.optInt("h", defaultRect.h)
                        )
                    } catch (_: Exception) {
                        defaultRect
                    }
                }
            }
            return defaultRect
        }
    }

    fun createSession(customTitle: String? = null): Long {
        synchronized(lock) {
            val nowStr = nowFormatted()
            val title = if (customTitle.isNullOrBlank()) {
                "Sesi Meeting — ${titleTimeFormatted()}"
            } else {
                customTitle.trim().take(120)
            }
            val cv = ContentValues().apply {
                put("title", title)
                put("created_at", nowStr)
                put("updated_at", nowStr)
            }
            return writableDatabase.insert("sessions", null, cv)
        }
    }

    fun renameSession(sessionId: Long, newTitle: String) {
        synchronized(lock) {
            val nowStr = nowFormatted()
            val cv = ContentValues().apply {
                put("title", newTitle.trim().take(120))
                put("updated_at", nowStr)
            }
            writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId.toString()))
        }
    }

    fun deleteSession(sessionId: Long) {
        synchronized(lock) {
            runInTransaction {
                writableDatabase.delete("caption_items", "session_id = ?", arrayOf(sessionId.toString()))
                writableDatabase.delete("sessions", "id = ?", arrayOf(sessionId.toString()))
            }
        }
    }

    fun clearSessionItems(sessionId: Long) {
        synchronized(lock) {
            val nowStr = nowFormatted()
            runInTransaction {
                writableDatabase.delete("caption_items", "session_id = ?", arrayOf(sessionId.toString()))
                val cv = ContentValues().apply { put("updated_at", nowStr) }
                writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId.toString()))
            }
        }
    }

    fun listSessions(searchQuery: String = ""): List<SessionRecord> {
        synchronized(lock) {
            val escaped = escapeLikeQuery(searchQuery)
            val wordSumExpr =
                "COALESCE(SUM(CASE WHEN c.text IS NULL OR TRIM(c.text) = '' THEN 0 " +
                    "ELSE LENGTH(TRIM(c.text)) - LENGTH(REPLACE(TRIM(c.text), ' ', '')) + 1 END), 0)"

            val sql = if (escaped.isNotEmpty()) {
                """
                SELECT s.id, s.title, s.created_at, s.updated_at,
                       COUNT(c.id) AS item_count,
                       $wordSumExpr AS word_count
                FROM sessions s
                LEFT JOIN caption_items c ON c.session_id = s.id
                WHERE LOWER(s.title) LIKE ? ESCAPE '\'
                   OR EXISTS (
                       SELECT 1 FROM caption_items ci
                       WHERE ci.session_id = s.id
                         AND (LOWER(ci.text) LIKE ? ESCAPE '\' OR LOWER(ci.speaker) LIKE ? ESCAPE '\')
                   )
                GROUP BY s.id
                ORDER BY s.id DESC
                """.trimIndent()
            } else {
                """
                SELECT s.id, s.title, s.created_at, s.updated_at,
                       COUNT(c.id) AS item_count,
                       $wordSumExpr AS word_count
                FROM sessions s
                LEFT JOIN caption_items c ON c.session_id = s.id
                GROUP BY s.id
                ORDER BY s.id DESC
                """.trimIndent()
            }

            val args = if (escaped.isNotEmpty()) arrayOf("%$escaped%", "%$escaped%", "%$escaped%") else emptyArray()
            val list = mutableListOf<SessionRecord>()
            try {
                readableDatabase.rawQuery(sql, args).use { cur ->
                    while (cur.moveToNext()) {
                        list.add(
                            SessionRecord(
                                id = cur.getLong(0),
                                title = cur.getString(1),
                                createdAt = cur.getString(2),
                                updatedAt = cur.getString(3),
                                itemCount = cur.getInt(4),
                                wordCount = cur.getInt(5)
                            )
                        )
                    }
                }
            } catch (_: SQLiteException) {
                return emptyList()
            }
            return list
        }
    }

    fun getSessionItems(sessionId: Long): MutableList<CaptionItem> {
        synchronized(lock) {
            val items = mutableListOf<CaptionItem>()
            readableDatabase.rawQuery(
                """
                SELECT id, speaker, initials, text, timestamp, created_at
                FROM caption_items
                WHERE session_id = ?
                ORDER BY id ASC
                """.trimIndent(),
                arrayOf(sessionId.toString())
            ).use { cur ->
                while (cur.moveToNext()) {
                    items.add(
                        CaptionItem(
                            id = cur.getLong(0),
                            sessionId = sessionId,
                            speaker = cur.getString(1),
                            initials = cur.getString(2),
                            text = cur.getString(3),
                            timestamp = cur.getString(4),
                            createdAt = cur.getDouble(5)
                        )
                    )
                }
            }
            return items
        }
    }

    fun addItem(sessionId: Long, speaker: String, initials: String, text: String, timestamp: String): Long {
        synchronized(lock) {
            val nowTs = System.currentTimeMillis() / 1000.0
            val nowStr = nowFormatted()
            val cv = ContentValues().apply {
                put("session_id", sessionId)
                put("speaker", speaker)
                put("initials", initials)
                put("text", text)
                put("timestamp", timestamp)
                put("created_at", nowTs)
            }
            val id = writableDatabase.insert("caption_items", null, cv)
            val sesCv = ContentValues().apply { put("updated_at", nowStr) }
            writableDatabase.update("sessions", sesCv, "id = ?", arrayOf(sessionId.toString()))
            return id
        }
    }

    fun updateItem(itemId: Long, sessionId: Long, speaker: String, initials: String, newText: String) {
        synchronized(lock) {
            val nowStr = nowFormatted()
            val cv = ContentValues().apply {
                put("speaker", speaker)
                put("initials", initials)
                put("text", newText)
            }
            writableDatabase.update("caption_items", cv, "id = ?", arrayOf(itemId.toString()))
            val sesCv = ContentValues().apply { put("updated_at", nowStr) }
            writableDatabase.update("sessions", sesCv, "id = ?", arrayOf(sessionId.toString()))
        }
    }

    fun renameSpeakerInSession(sessionId: Long, oldSpeaker: String, newSpeaker: String, newInitials: String) {
        synchronized(lock) {
            val nowStr = nowFormatted()
            runInTransaction {
                val cv = ContentValues().apply {
                    put("speaker", newSpeaker.take(80))
                    put("initials", newInitials.take(4))
                }
                writableDatabase.update(
                    "caption_items",
                    cv,
                    "session_id = ? AND speaker = ?",
                    arrayOf(sessionId.toString(), oldSpeaker)
                )
                val sesCv = ContentValues().apply { put("updated_at", nowStr) }
                writableDatabase.update("sessions", sesCv, "id = ?", arrayOf(sessionId.toString()))
            }
        }
    }
}

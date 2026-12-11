package com.devbao.folioagent.todo

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 待办的持久化层。所有方法都是阻塞的 SQLite 调用，由 [ToolDispatcher] 的协程在 IO 线程执行。
 *
 * 时间列统一存 epoch 毫秒：ISO 8601 字符串的小数位长度不固定，字典序比较和真实时间顺序不一致，
 * 用整数列可以避免这个问题，读出时再转回 UTC 的 ISO 8601。
 */
internal class TodoStore(context: Context) : SQLiteOpenHelper(context, "todos.db", null, 1) {

    private data class Row(
        val id: Long,
        val title: String,
        val notes: String?,
        val plannedOn: String?,
        val priority: String,
        val createdAt: Instant,
        val completedAt: Instant?,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("status", if (completedAt == null) "pending" else "completed")
            .apply {
                notes?.let { put("notes", it) }
                plannedOn?.let { put("plannedOn", it) }
                put("priority", priority)
                put("createdAt", createdAt.toString())
                completedAt?.let { put("completedAt", it.toString()) }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE todos(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              title TEXT NOT NULL,
              notes TEXT,
              planned_on TEXT,
              priority TEXT NOT NULL DEFAULT 'normal',
              created_at INTEGER NOT NULL,
              completed_at INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_todos_planned ON todos(planned_on)")
        db.execSQL(
            """
            CREATE TABLE requests(
              request_id TEXT PRIMARY KEY,
              response TEXT NOT NULL,
              created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 尚未发布正式版本，升级直接重建；发布后需要改成迁移。
        db.execSQL("DROP TABLE IF EXISTS requests")
        db.execSQL("DROP TABLE IF EXISTS todos")
        onCreate(db)
    }

    /**
     * 执行一次写操作并把结果按 requestId 落盘，实现跨进程重启的重放。
     *
     * 回放命中时直接返回上次的 data；[key] 为 null 时只执行不记录。
     * 块内抛异常时事务回滚，不会留下半成品也不会记录请求。
     */
    fun once(key: String?, now: Instant, block: (SQLiteDatabase) -> JSONObject): JSONObject {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (key != null) {
                replay(db, key)?.let {
                    db.setTransactionSuccessful()
                    return it
                }
            }
            val result = block(db)
            if (key != null) {
                db.insertOrThrow(
                    "requests",
                    null,
                    ContentValues().apply {
                        put("request_id", key)
                        put("response", result.toString())
                        put("created_at", now.toEpochMilli())
                    },
                )
                pruneRequests(db)
            }
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun create(input: JSONObject, now: Instant, key: String?): JSONObject = once(key, now) { db ->
        val title = input.requiredText("title").trim()
        if (title.isEmpty() || title.length > 200) {
            throw InvalidInputException("title 需要 1 到 200 个字符")
        }
        val notes = input.optionalText("notes")?.trim()?.takeIf { it.isNotEmpty() }?.also {
            if (it.length > 2000) throw InvalidInputException("notes 最多 2000 个字符")
        }
        val plannedOn = input.optionalText("plannedOn")?.let(::parseDate)
        val priority = input.optionalText("priority")?.let(::parsePriority) ?: "normal"
        val values = ContentValues().apply {
            put("title", title)
            putNull("notes")
            notes?.let { put("notes", it) }
            plannedOn?.let { put("planned_on", it.toString()) }
            put("priority", priority)
            put("created_at", now.toEpochMilli())
        }
        val id = db.insertOrThrow("todos", null, values)
        read(db, id)
    }

    fun list(input: JSONObject): JSONObject {
        val status = input.optionalText("status") ?: "all"
        if (status !in setOf("all", "pending", "completed")) {
            throw InvalidInputException("status 只能是 all、pending 或 completed")
        }
        val plannedOn = input.optionalText("plannedOn")?.let(::parseDate)
        val query = input.optionalText("query")?.trim()?.takeIf { it.isNotEmpty() }
        val limit = input.optionalInt("limit")?.also {
            if (it !in 1..100) throw InvalidInputException("limit 需要 1 到 100")
        } ?: DEFAULT_LIST_LIMIT

        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        when (status) {
            "pending" -> where += "completed_at IS NULL"
            "completed" -> where += "completed_at IS NOT NULL"
        }
        plannedOn?.let {
            where += "planned_on = ?"
            args += it.toString()
        }
        query?.let {
            where += "(title LIKE ? ESCAPE '\\' OR IFNULL(notes, '') LIKE ? ESCAPE '\\')"
            val pattern = "%${escapeLike(it)}%"
            args += pattern
            args += pattern
        }
        val selection = where.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        val total = db().rawQuery(
            "SELECT COUNT(*) FROM todos" + (selection?.let { " WHERE $it" } ?: ""),
            args.toTypedArray(),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        val rows = select(
            selection = selection,
            args = args.toTypedArray(),
            orderBy = "completed_at IS NOT NULL, planned_on IS NULL, planned_on, created_at DESC",
            limit = limit,
        )
        return JSONObject()
            .put("todos", JSONArray().apply { rows.forEach { put(it.toJson()) } })
            .put("total", total)
    }

    fun get(id: Long): JSONObject = read(db(), id)

    fun update(input: JSONObject, id: Long, now: Instant, key: String?): JSONObject = once(key, now) { db ->
        val current = readRow(db, id)
        val values = ContentValues()

        input.optionalText("title")?.let { raw ->
            val title = raw.trim()
            if (title.isEmpty() || title.length > 200) {
                throw InvalidInputException("title 需要 1 到 200 个字符")
            }
            values.put("title", title)
        }
        // 空字符串表示清空该字段，因此 null 和空串要区分对待。
        if (input.has("notes")) {
            val notes = input.optionalText("notes")?.trim()?.takeIf { it.isNotEmpty() }
            if (notes != null && notes.length > 2000) throw InvalidInputException("notes 最多 2000 个字符")
            if (notes == null) values.putNull("notes") else values.put("notes", notes)
        }
        if (input.has("plannedOn")) {
            val plannedOn = input.optionalText("plannedOn")?.let(::parseDate)
            if (plannedOn == null) values.putNull("planned_on") else values.put("planned_on", plannedOn.toString())
        }
        input.optionalText("priority")?.let { values.put("priority", parsePriority(it)) }

        if (values.size() == 0) return@once current.toJson()
        db.update("todos", values, "id = ?", arrayOf(id.toString()))
        read(db, id)
    }

    fun setCompleted(id: Long, completed: Boolean, now: Instant, key: String?): JSONObject = once(key, now) { db ->
        val current = readRow(db, id)
        val isDone = current.completedAt != null
        when {
            // 重复标记不改变首次完成时间。
            completed && isDone -> current.toJson()
            !completed && !isDone -> current.toJson()
            else -> {
                val values = ContentValues()
                if (completed) values.put("completed_at", now.toEpochMilli()) else values.putNull("completed_at")
                db.update("todos", values, "id = ?", arrayOf(id.toString()))
                read(db, id)
            }
        }
    }

    fun delete(id: Long, now: Instant, key: String?): JSONObject = once(key, now) { db ->
        readRow(db, id)
        db.delete("todos", "id = ?", arrayOf(id.toString()))
        JSONObject().put("id", id).put("deleted", true)
    }

    /**
     * 今日汇总：按 [zone] 的自然日切分，只统计到 [enteredAt] 为止。
     */
    fun today(enteredAt: Instant, zone: ZoneId): JSONObject {
        val day = enteredAt.atZone(zone).toLocalDate()
        val start = day.atStartOfDay(zone).toInstant()
        val cutoff = if (enteredAt.isAfter(start)) enteredAt else start
        val completed = select(
            selection = "completed_at IS NOT NULL AND completed_at >= ? AND completed_at <= ?",
            args = arrayOf(start.toEpochMilli().toString(), cutoff.toEpochMilli().toString()),
            orderBy = "completed_at DESC",
            limit = TODAY_LIMIT,
        )
        val due = select(
            selection = "planned_on = ? AND completed_at IS NULL",
            args = arrayOf(day.toString()),
            orderBy = PRIORITY_ORDER,
            limit = TODAY_LIMIT,
        )
        val dayText = day.toString()
        val overdue = select(
            selection = "planned_on IS NOT NULL AND planned_on < ? AND completed_at IS NULL",
            args = arrayOf(dayText),
            orderBy = "planned_on, $PRIORITY_ORDER",
            limit = TODAY_LIMIT,
        )
        return JSONObject()
            .put("completed", JSONArray().apply { completed.forEach { put(it.toJson()) } })
            .put("due", JSONArray().apply { due.forEach { put(it.toJson()) } })
            .put("overdue", JSONArray().apply { overdue.forEach { put(it.toJson()) } })
    }

    // —— 内部查询与解析 ——

    private fun db(): SQLiteDatabase = readableDatabase

    private fun select(
        selection: String?,
        args: Array<String>,
        orderBy: String,
        limit: Int,
    ): List<Row> {
        val sql = buildString {
            append("SELECT id, title, notes, planned_on, priority, created_at, completed_at FROM todos")
            selection?.let { append(" WHERE ").append(it) }
            append(" ORDER BY ").append(orderBy)
            if (limit >= 0) append(" LIMIT ").append(limit)
        }
        return db().rawQuery(sql, args.ifEmpty { null }).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toRow()) }
        }
    }

    private fun read(db: SQLiteDatabase, id: Long): JSONObject = readRow(db, id).toJson()

    private fun readRow(db: SQLiteDatabase, id: Long): Row {
        val cursor = db.rawQuery(
            "SELECT id, title, notes, planned_on, priority, created_at, completed_at FROM todos WHERE id = ?",
            arrayOf(id.toString()),
        )
        cursor.use {
            if (!it.moveToFirst()) throw InvalidInputException("待办 $id 不存在")
            return it.toRow()
        }
    }

    private fun Cursor.toRow(): Row = Row(
        id = getLong(getColumnIndexOrThrow("id")),
        title = getString(getColumnIndexOrThrow("title")),
        notes = getColumnIndexOrThrow("notes").let { if (isNull(it)) null else getString(it) },
        plannedOn = getColumnIndexOrThrow("planned_on").let { if (isNull(it)) null else getString(it) },
        priority = getString(getColumnIndexOrThrow("priority")),
        createdAt = Instant.ofEpochMilli(getLong(getColumnIndexOrThrow("created_at"))),
        completedAt = getColumnIndexOrThrow("completed_at").let {
            if (isNull(it)) null else Instant.ofEpochMilli(getLong(it))
        },
    )

    private fun replay(db: SQLiteDatabase, key: String): JSONObject? =
        db.rawQuery("SELECT response FROM requests WHERE request_id = ?", arrayOf(key)).use { cursor ->
            if (cursor.moveToFirst()) JSONObject(cursor.getString(0)) else null
        }

    /** 只保留最近的 [REQUEST_HISTORY] 条请求记录，避免表无限增长。 */
    private fun pruneRequests(db: SQLiteDatabase) {
        db.execSQL(
            "DELETE FROM requests WHERE request_id NOT IN " +
                "(SELECT request_id FROM requests ORDER BY created_at DESC LIMIT ?)",
            arrayOf(REQUEST_HISTORY),
        )
    }

    private fun JSONObject.requiredText(name: String): String = TodoArgs.requiredText(this, name)

    private fun JSONObject.optionalText(name: String): String? = TodoArgs.text(this, name)

    private fun JSONObject.optionalInt(name: String): Int? = TodoArgs.integer(this, name)

    private fun parseDate(text: String): LocalDate = TodoArgs.date(text)

    private fun parsePriority(text: String): String = TodoArgs.priority(text)

    private fun escapeLike(text: String): String = TodoArgs.likeText(text)

    private companion object {
        const val DEFAULT_LIST_LIMIT = 20
        const val TODAY_LIMIT = 20
        const val REQUEST_HISTORY = 256
        const val PRIORITY_ORDER = "CASE priority WHEN 'high' THEN 0 WHEN 'normal' THEN 1 ELSE 2 END"
    }
}

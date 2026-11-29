package com.example.phonelab.systems

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Logical row transport. Never execute SQL or open any database supplied by a backup. */
internal object PhoneBackupRows {
    private const val MAX_ROWS = 100_000
    private const val KEYS = "world campaign persona contact"
    private const val ORDER = "world,campaign,persona,contact"
    private data class Table(val name: String, val columns: List<String>, val order: String)
    private fun table(name: String, columns: String, order: String = ORDER) =
        Table(name, ("$KEYS $columns").split(' '), order)
    private val tables = listOf(
        table("phone_contact", "role name"),
        table("phone_text", "seq id chapter speaker body stamp", "seq"),
        table("phone_carry", "id dest body chapter", "rowid"),
        table("phone_source", "carry message position"),
        table("phone_generation", "message requested resolved provider prompt completion total reasoning cached cost finish duration")
    )
    private val intFields = setOf("seq", "chapter", "stamp", "position", "prompt", "completion", "total", "reasoning", "cached", "duration")
    private val optional = setOf("requested", "resolved", "provider", "prompt", "completion", "total", "reasoning", "cached", "cost", "finish", "duration")

    fun empty() = JSONObject().apply { tables.forEach { put(it.name, JSONArray()) } }

    fun read(db: SQLiteDatabase, include: (ThreadKey) -> Boolean): JSONObject {
        val result = JSONObject()
        var count = 0
        tables.forEach { table ->
            val items = JSONArray()
            db.query(table.name, table.columns.toTypedArray(), null, null, null, null, table.order).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = ThreadKey(PhoneScope(cursor.getString(0), cursor.getString(1), cursor.getString(2)), cursor.getString(3))
                    if (!include(key)) continue
                    require(++count <= MAX_ROWS) { "Phone backup has too many saved records." }
                    val item = JSONObject()
                    table.columns.forEachIndexed { i, name -> item.put(name, when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
                        else -> error("Unexpected Phone backup value.")
                    }) }
                    items.put(item)
                }
            }
            result.put(table.name, items)
        }
        return result
    }

    fun replace(db: SQLiteDatabase, state: JSONObject, allowed: (ThreadKey) -> Boolean) {
        tables.asReversed().forEach { db.delete(it.name, null, null) }
        insert(db, state, allowed, preserveSqliteSequence = true)
    }

    fun insert(
        db: SQLiteDatabase, state: JSONObject, allowed: (ThreadKey) -> Boolean, preserveSqliteSequence: Boolean
    ) {
        require(state.keys().asSequence().toSet() == tables.map { it.name }.toSet()) { "Unknown Phone backup data." }
        var count = 0
        tables.forEach { table ->
            val items = state.getJSONArray(table.name)
            repeat(items.length()) { i ->
                require(++count <= MAX_ROWS) { "Phone backup has too many saved records." }
                val row = items.getJSONObject(i)
                require(row.keys().asSequence().toSet() == table.columns.toSet()) { "Unknown Phone backup field." }
                val key = ThreadKey(PhoneScope(row.typedString("world"), row.typedString("campaign"), row.typedString("persona")), row.typedString("contact"))
                require(allowed(key)) { "Phone backup refers to an unrelated Story, Campaign or Persona." }
                val values = ContentValues()
                table.columns.forEach { field ->
                    val value = row.get(field)
                    when {
                        value == JSONObject.NULL -> {
                            require(field in optional)
                            values.putNull(field)
                        }
                        field in intFields -> {
                            require(value is Int || value is Long)
                            val n = (value as Number).toLong()
                            require(when (field) {
                                "seq" -> n > 0
                                "chapter" -> n in 1..Int.MAX_VALUE.toLong()
                                "position" -> n in 0..31
                                "stamp", "duration" -> n >= 0
                                else -> n in 0..Int.MAX_VALUE.toLong()
                            }) { "Invalid Phone number." }
                            if (field != "seq" || preserveSqliteSequence) values.put(field, n)
                        }
                        field == "cost" -> {
                            require(value is Number && value.toDouble().isFinite() && value.toDouble() >= 0)
                            values.put(field, value.toDouble())
                        }
                        else -> {
                            val text = row.typedString(field)
                            require('\u0000' !in text)
                            when (field) {
                                "name" -> boundedText(text, 120)
                                "body" -> if (table.name != "phone_text" || text.isNotEmpty())
                                    boundedText(text, if (table.name == "phone_text") 4000 else 12000) else Unit
                                "role" -> ContactRole.valueOf(text)
                                "speaker" -> Speaker.valueOf(text)
                                "dest" -> Destination.valueOf(text)
                                "requested", "resolved", "provider", "finish" -> boundedText(text, 512)
                                else -> stableId(text)
                            }
                            values.put(field, text)
                        }
                    }
                }
                db.insertOrThrow(table.name, null, values)
            }
        }
    }

    private fun JSONObject.typedString(name: String): String = get(name) as? String
        ?: throw IllegalArgumentException("Invalid Phone backup string.")
}

package com.assistant.silentpro

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HistoryRecord(
    val id: Long,
    val timestamp: String,
    val userCommand: String,
    val actionSummary: String,
    val status: String
)

class HistoryDatabase(context: Context) :
    SQLiteOpenHelper(context, "SilentAgentHistory.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp TEXT NOT NULL,
                user_command TEXT NOT NULL,
                action_summary TEXT NOT NULL,
                status TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS history")
        onCreate(db)
    }

    fun insertRecord(userCommand: String, actionSummary: String, status: String): Long {
        val db = writableDatabase
        val sdf = SimpleDateFormat("dd MMM yyyy, hh:mm:ss a", Locale.getDefault())
        val currentTime = sdf.format(Date())

        val values = ContentValues().apply {
            put("timestamp", currentTime)
            put("user_command", userCommand)
            put("action_summary", actionSummary)
            put("status", status)
        }
        return db.insert("history", null, values)
    }

    fun getAllRecords(): List<HistoryRecord> {
        val list = mutableListOf<HistoryRecord>()
        val db = readableDatabase
        val cursor = db.rawQuery("SELECT * FROM history ORDER BY id DESC", null)
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    HistoryRecord(
                        id = it.getLong(it.getColumnIndexOrThrow("id")),
                        timestamp = it.getString(it.getColumnIndexOrThrow("timestamp")),
                        userCommand = it.getString(it.getColumnIndexOrThrow("user_command")),
                        actionSummary = it.getString(it.getColumnIndexOrThrow("action_summary")),
                        status = it.getString(it.getColumnIndexOrThrow("status"))
                    )
                )
            }
        }
        return list
    }

    fun getRecentContext(limit: Int = 5): String {
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT user_command, action_summary, status FROM history ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        val contextBuilder = StringBuilder()
        val items = mutableListOf<String>()
        cursor.use {
            while (it.moveToNext()) {
                val cmd = it.getString(0)
                val act = it.getString(1)
                val st = it.getString(2)
                items.add("User: \"$cmd\" -> Action: $act [$st]")
            }
        }
        items.reversed().forEach { contextBuilder.appendLine(it) }
        return contextBuilder.toString().trim()
    }

    fun clearHistory() {
        writableDatabase.execSQL("DELETE FROM history")
    }
}

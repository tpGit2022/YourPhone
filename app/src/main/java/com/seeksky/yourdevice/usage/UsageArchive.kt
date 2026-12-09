package com.seeksky.yourdevice.usage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

internal class UsageArchive(context: Context) : SQLiteOpenHelper(
    context,
    context.noBackupFilesDir.resolve("usage_history.db").absolutePath,
    null,
    1,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE usage_events (
                id INTEGER PRIMARY KEY,
                time_ms INTEGER NOT NULL,
                kind TEXT NOT NULL,
                package_name TEXT NOT NULL,
                activity TEXT NOT NULL,
                UNIQUE (time_ms, kind, package_name, activity)
            )""",
        )
        db.execSQL("CREATE INDEX usage_events_by_time ON usage_events (time_ms)")
        db.execSQL("CREATE TABLE app_labels (package_name TEXT PRIMARY KEY NOT NULL, label TEXT NOT NULL)")
        db.execSQL("CREATE TABLE coverage (start_ms INTEGER PRIMARY KEY, end_ms INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Missing usage archive migration from $oldVersion to $newVersion")
    }

    fun latestArchivedTime(): Long? = readableDatabase.rawQuery("SELECT MAX(end_ms) FROM coverage", null).use {
        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
    }

    fun append(events: List<UsageEvent>, labels: Map<String, String>, coverage: UsageCoverage) {
        writableDatabase.transaction {
            compileStatement("INSERT OR IGNORE INTO usage_events (time_ms, kind, package_name, activity) VALUES (?, ?, ?, ?)").use { insert ->
                for (event in events) {
                    insert.bindLong(1, event.time)
                    insert.bindString(2, event.kind.name)
                    insert.bindString(3, event.packageName.orEmpty())
                    insert.bindString(4, event.activity.orEmpty())
                    insert.executeInsert()
                }
            }
            compileStatement("INSERT OR REPLACE INTO app_labels (package_name, label) VALUES (?, ?)").use { insert ->
                for ((name, label) in labels) {
                    insert.bindString(1, name)
                    insert.bindString(2, label)
                    insert.executeInsert()
                }
            }

            // Keep disjoint ranges so a missing stretch of system history cannot extend a session.
            val overlaps = "start_ms <= ? AND end_ms >= ?"
            val bounds = arrayOf(coverage.end.toString(), coverage.start.toString())
            val merged = rawQuery("SELECT MIN(start_ms), MAX(end_ms) FROM coverage WHERE $overlaps", bounds).use {
                if (it.moveToFirst() && !it.isNull(0)) {
                    UsageCoverage(minOf(coverage.start, it.getLong(0)), maxOf(coverage.end, it.getLong(1)))
                } else {
                    coverage
                }
            }
            delete("coverage", overlaps, bounds)
            execSQL("INSERT INTO coverage (start_ms, end_ms) VALUES (?, ?)", arrayOf(merged.start, merged.end))
        }
    }

    fun coverage(start: Long, end: Long): List<UsageCoverage> = readableDatabase.rawQuery(
        "SELECT start_ms, end_ms FROM coverage WHERE start_ms < ? AND end_ms > ? ORDER BY start_ms",
        arrayOf(end.toString(), start.toString()),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(UsageCoverage(cursor.getLong(0), cursor.getLong(1)))
        }
    }

    fun events(start: Long, end: Long): List<UsageEvent> = readableDatabase.rawQuery(
        "SELECT time_ms, kind, package_name, activity FROM usage_events WHERE time_ms >= ? AND time_ms < ? ORDER BY time_ms, id",
        arrayOf(start.toString(), end.toString()),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    UsageEvent(
                        cursor.getLong(0),
                        UsageEventKind.valueOf(cursor.getString(1)),
                        cursor.getString(2).ifEmpty { null },
                        cursor.getString(3).ifEmpty { null },
                    ),
                )
            }
        }
    }

    fun label(packageName: String): String? = readableDatabase.rawQuery(
        "SELECT label FROM app_labels WHERE package_name = ?",
        arrayOf(packageName),
    ).use { if (it.moveToFirst()) it.getString(0) else null }
}

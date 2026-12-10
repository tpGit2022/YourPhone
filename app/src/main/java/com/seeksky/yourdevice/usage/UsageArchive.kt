package com.seeksky.yourdevice.usage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

internal class UsageArchive(context: Context, private val localUserId: Int) : SQLiteOpenHelper(
    context,
    context.noBackupFilesDir.resolve("usage_history.db").absolutePath,
    null,
    3,
) {
    override fun onCreate(db: SQLiteDatabase) {
        createArchiveTables(db)
        createStoppedBackfillTable(db)
    }

    private fun createArchiveTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE usage_events (
                id INTEGER PRIMARY KEY,
                user_id INTEGER NOT NULL,
                time_ms INTEGER NOT NULL,
                kind TEXT NOT NULL,
                package_name TEXT NOT NULL,
                activity TEXT NOT NULL,
                UNIQUE (user_id, time_ms, kind, package_name, activity)
            )""",
        )
        db.execSQL("CREATE INDEX usage_events_by_user_time ON usage_events (user_id, time_ms)")
        db.execSQL("""CREATE TABLE app_labels (
            user_id INTEGER NOT NULL, package_name TEXT NOT NULL, label TEXT NOT NULL, PRIMARY KEY (user_id, package_name)
        )""")
        db.execSQL("""CREATE TABLE coverage (
            user_id INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, PRIMARY KEY (user_id, start_ms)
        )""")
    }

    private fun createStoppedBackfillTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE stopped_event_backfills (user_id INTEGER PRIMARY KEY NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..2 && newVersion == 3)
        if (oldVersion == 1) migrateToPerUserArchive(db)
        createStoppedBackfillTable(db)
    }

    private fun migrateToPerUserArchive(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE usage_events RENAME TO old_usage_events")
        db.execSQL("ALTER TABLE app_labels RENAME TO old_app_labels")
        db.execSQL("ALTER TABLE coverage RENAME TO old_coverage")
        createArchiveTables(db)
        val user = arrayOf(localUserId)
        db.execSQL("""INSERT INTO usage_events (id, user_id, time_ms, kind, package_name, activity)
            SELECT id, ?, time_ms, kind, package_name, activity FROM old_usage_events""", user)
        db.execSQL("INSERT INTO app_labels SELECT ?, package_name, label FROM old_app_labels", user)
        db.execSQL("INSERT INTO coverage SELECT ?, start_ms, end_ms FROM old_coverage", user)
        db.execSQL("DROP TABLE old_usage_events")
        db.execSQL("DROP TABLE old_app_labels")
        db.execSQL("DROP TABLE old_coverage")
    }

    fun latestArchivedTime(userId: Int): Long? = readableDatabase.rawQuery(
        "SELECT MAX(end_ms) FROM coverage WHERE user_id = ?", arrayOf(userId.toString()),
    ).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    fun hasBackfilledStoppedEvents(userId: Int): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM stopped_event_backfills WHERE user_id = ?", arrayOf(userId.toString()),
    ).use { it.moveToFirst() }

    fun append(
        userId: Int,
        events: List<UsageEvent>,
        labels: Map<String, String>,
        coverage: UsageCoverage,
        stoppedEventsBackfilled: Boolean,
    ) {
        writableDatabase.transaction {
            compileStatement("""INSERT OR IGNORE INTO usage_events (user_id, time_ms, kind, package_name, activity)
                VALUES (?, ?, ?, ?, ?)""").use { insert ->
                insert.bindLong(1, userId.toLong())
                for (event in events) {
                    insert.bindLong(2, event.time)
                    insert.bindString(3, event.kind.name)
                    insert.bindString(4, event.packageName.orEmpty())
                    insert.bindString(5, event.activity.orEmpty())
                    insert.executeInsert()
                }
            }
            compileStatement("INSERT OR REPLACE INTO app_labels (user_id, package_name, label) VALUES (?, ?, ?)").use { insert ->
                insert.bindLong(1, userId.toLong())
                for ((name, label) in labels) {
                    insert.bindString(2, name)
                    insert.bindString(3, label)
                    insert.executeInsert()
                }
            }

            // Keep disjoint ranges so a missing stretch of system history cannot extend a session.
            val overlaps = "user_id = ? AND start_ms <= ? AND end_ms >= ?"
            val bounds = arrayOf(userId.toString(), coverage.end.toString(), coverage.start.toString())
            val merged = rawQuery("SELECT MIN(start_ms), MAX(end_ms) FROM coverage WHERE $overlaps", bounds).use {
                if (it.moveToFirst() && !it.isNull(0)) {
                    UsageCoverage(minOf(coverage.start, it.getLong(0)), maxOf(coverage.end, it.getLong(1)))
                } else {
                    coverage
                }
            }
            delete("coverage", overlaps, bounds)
            execSQL("INSERT INTO coverage (user_id, start_ms, end_ms) VALUES (?, ?, ?)", arrayOf(userId.toLong(), merged.start, merged.end))
            if (stoppedEventsBackfilled) {
                execSQL("INSERT OR IGNORE INTO stopped_event_backfills (user_id) VALUES (?)", arrayOf(userId))
            }
        }
    }

    fun coverage(start: Long, end: Long): Map<Int, List<UsageCoverage>> = readableDatabase.rawQuery(
        "SELECT user_id, start_ms, end_ms FROM coverage WHERE start_ms < ? AND end_ms > ? ORDER BY user_id, start_ms",
        arrayOf(end.toString(), start.toString()),
    ).use { cursor ->
        val ranges = mutableMapOf<Int, MutableList<UsageCoverage>>()
        while (cursor.moveToNext()) {
            ranges.getOrPut(cursor.getInt(0), ::mutableListOf).add(UsageCoverage(cursor.getLong(1), cursor.getLong(2)))
        }
        ranges
    }

    fun events(userId: Int, start: Long, end: Long): List<UsageEvent> = readableDatabase.rawQuery(
        """SELECT time_ms, kind, package_name, activity FROM usage_events
            WHERE user_id = ? AND time_ms >= ? AND time_ms < ? ORDER BY time_ms, id""",
        arrayOf(userId.toString(), start.toString(), end.toString()),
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

    fun label(userId: Int, packageName: String): String? = readableDatabase.rawQuery(
        "SELECT label FROM app_labels WHERE user_id = ? AND package_name = ?",
        arrayOf(userId.toString(), packageName),
    ).use { if (it.moveToFirst()) it.getString(0) else null }
}

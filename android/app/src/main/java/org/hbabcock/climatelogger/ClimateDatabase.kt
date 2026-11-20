package org.hbabcock.climatelogger

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

/** A device the app follows: an ntfy subscription, plus what its messages said. */
data class Device(
    val rowId: Long,
    val subscription: NtfySubscription,
    val token: String,
    val deviceId: String,
    val deviceName: String,
    val firmwareVersion: String,
    val intervalS: Long,
    val lastMessageId: String?,
    val lastFetchUnixTimeS: Long,
    val lastFetchProblem: String,
    val newestReading: Reading?,
    val readingCount: Long,
) {
    val displayName: String get() = deviceName.ifEmpty { subscription.topic }
}

/** What the newest message on a topic said about its device. */
data class DeviceDetails(val deviceId: String, val deviceName: String, val firmwareVersion: String, val intervalS: Long)

/**
 * The phone's copy of every device's readings, in SQLite. Readings are keyed by
 * device and time, so the protocol's repeated readings are ignored on insert.
 */
class ClimateDatabase(context: Context) : SQLiteOpenHelper(context, "climate.db", null, 1) {

    override fun onConfigure(database: SQLiteDatabase) {
        database.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE devices (
                row_id INTEGER PRIMARY KEY AUTOINCREMENT,
                server TEXT NOT NULL,
                topic TEXT NOT NULL,
                token TEXT NOT NULL DEFAULT '',
                device_id TEXT NOT NULL DEFAULT '',
                device_name TEXT NOT NULL DEFAULT '',
                firmware_version TEXT NOT NULL DEFAULT '',
                interval_s INTEGER NOT NULL DEFAULT 0,
                last_message_id TEXT,
                last_fetch_unix_time_s INTEGER NOT NULL DEFAULT 0,
                last_fetch_problem TEXT NOT NULL DEFAULT '',
                added_unix_time_s INTEGER NOT NULL,
                UNIQUE (server, topic)
            )
            """.trimIndent(),
        )
        database.execSQL(
            """
            CREATE TABLE readings (
                device_row_id INTEGER NOT NULL REFERENCES devices (row_id) ON DELETE CASCADE,
                unix_time_s INTEGER NOT NULL,
                temperature_c REAL NOT NULL,
                relative_humidity_percent REAL NOT NULL,
                pressure_hpa REAL NOT NULL,
                PRIMARY KEY (device_row_id, unix_time_s)
            ) WITHOUT ROWID
            """.trimIndent(),
        )
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 is the only schema so far.
    }

    /** Returns the new device's row ID, or null if this subscription is already followed. */
    fun addDevice(subscription: NtfySubscription, token: String, nowUnixTimeS: Long): Long? {
        val values = ContentValues().apply {
            put("server", subscription.server)
            put("topic", subscription.topic)
            put("token", token)
            put("added_unix_time_s", nowUnixTimeS)
        }
        val rowId = writableDatabase.insertWithOnConflict("devices", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        return rowId.takeIf { it != -1L }
    }

    fun removeDevice(rowId: Long) {
        writableDatabase.delete("devices", "row_id = ?", arrayOf(rowId.toString()))
    }

    fun devices(): List<Device> = readableDatabase.rawQuery("$DEVICE_QUERY ORDER BY d.added_unix_time_s", null).use { cursor ->
        generateSequence { if (cursor.moveToNext()) cursor.toDevice() else null }.toList()
    }

    fun device(rowId: Long): Device? =
        readableDatabase.rawQuery("$DEVICE_QUERY WHERE d.row_id = ?", arrayOf(rowId.toString())).use { cursor ->
            if (cursor.moveToFirst()) cursor.toDevice() else null
        }

    fun deviceBySubscription(subscription: NtfySubscription): Device? =
        readableDatabase.rawQuery(
            "$DEVICE_QUERY WHERE d.server = ? AND d.topic = ?",
            arrayOf(subscription.server, subscription.topic),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toDevice() else null }

    /** The device with this device_id, as its messages gave it; the oldest if there are several. */
    fun deviceByDeviceId(deviceId: String): Device? =
        readableDatabase.rawQuery(
            "$DEVICE_QUERY WHERE d.device_id = ? ORDER BY d.added_unix_time_s LIMIT 1",
            arrayOf(deviceId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toDevice() else null }

    /**
     * Points a device at a new subscription or token. Its readings stay. A new topic
     * is read from its start, since the old topic's message IDs mean nothing there.
     */
    fun updateSubscription(rowId: Long, subscription: NtfySubscription, token: String) {
        val current = device(rowId) ?: return
        val values = ContentValues().apply {
            put("server", subscription.server)
            put("topic", subscription.topic)
            put("token", token)
            if (current.subscription != subscription) {
                putNull("last_message_id")
                put("last_fetch_problem", "")
            }
        }
        writableDatabase.update("devices", values, "row_id = ?", arrayOf(rowId.toString()))
    }

    /** Readings at or after sinceUnixTimeS, oldest first. */
    fun readings(rowId: Long, sinceUnixTimeS: Long = 0): List<Reading> =
        readableDatabase.rawQuery(
            """
            SELECT unix_time_s, temperature_c, relative_humidity_percent, pressure_hpa FROM readings
            WHERE device_row_id = ? AND unix_time_s >= ? ORDER BY unix_time_s
            """.trimIndent(),
            arrayOf(rowId.toString(), sinceUnixTimeS.toString()),
        ).use { cursor ->
            generateSequence {
                if (cursor.moveToNext()) {
                    Reading(cursor.getLong(0), cursor.getDouble(1), cursor.getDouble(2), cursor.getDouble(3))
                } else {
                    null
                }
            }.toList()
        }

    /** Returns how many readings were new. */
    fun insertReadings(rowId: Long, readings: List<Reading>): Int {
        var insertedCount = 0
        writableDatabase.transaction {
            for (reading in readings) {
                val values = ContentValues().apply {
                    put("device_row_id", rowId)
                    put("unix_time_s", reading.unixTimeS)
                    put("temperature_c", reading.temperatureC)
                    put("relative_humidity_percent", reading.relativeHumidityPercent)
                    put("pressure_hpa", reading.pressureHpa)
                }
                if (insertWithOnConflict("readings", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                    insertedCount++
                }
            }
        }
        return insertedCount
    }

    fun recordFetch(rowId: Long, details: DeviceDetails?, lastMessageId: String?, nowUnixTimeS: Long, problem: String) {
        val values = ContentValues().apply {
            if (details != null) {
                put("device_id", details.deviceId)
                put("device_name", details.deviceName)
                put("firmware_version", details.firmwareVersion)
                put("interval_s", details.intervalS)
            }
            if (lastMessageId != null) put("last_message_id", lastMessageId)
            put("last_fetch_unix_time_s", nowUnixTimeS)
            put("last_fetch_problem", problem)
        }
        writableDatabase.update("devices", values, "row_id = ?", arrayOf(rowId.toString()))
    }

    private fun Cursor.toDevice(): Device {
        val newestTime = if (isNull(12)) null else getLong(12)
        return Device(
            rowId = getLong(0),
            subscription = NtfySubscription(getString(1), getString(2)),
            token = getString(3),
            deviceId = getString(4),
            deviceName = getString(5),
            firmwareVersion = getString(6),
            intervalS = getLong(7),
            lastMessageId = if (isNull(8)) null else getString(8),
            lastFetchUnixTimeS = getLong(9),
            lastFetchProblem = getString(10),
            readingCount = getLong(11),
            newestReading = newestTime?.let { Reading(it, getDouble(13), getDouble(14), getDouble(15)) },
        )
    }

    private companion object {
        // Each device with its reading count and newest reading.
        val DEVICE_QUERY = """
            SELECT d.row_id, d.server, d.topic, d.token, d.device_id, d.device_name, d.firmware_version,
                   d.interval_s, d.last_message_id, d.last_fetch_unix_time_s, d.last_fetch_problem,
                   (SELECT COUNT(*) FROM readings r WHERE r.device_row_id = d.row_id),
                   n.unix_time_s, n.temperature_c, n.relative_humidity_percent, n.pressure_hpa
            FROM devices d
            LEFT JOIN readings n ON n.device_row_id = d.row_id AND n.unix_time_s =
                (SELECT MAX(unix_time_s) FROM readings m WHERE m.device_row_id = d.row_id)
        """.trimIndent()
    }
}

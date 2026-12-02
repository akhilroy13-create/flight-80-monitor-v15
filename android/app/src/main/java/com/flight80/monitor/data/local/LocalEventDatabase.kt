package com.flight80.monitor.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.flight80.monitor.alerts.AlertCategory
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus

private class Flight80SqliteHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS alert_queue (
                event_id TEXT PRIMARY KEY,
                family_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                device_owner_uid TEXT NOT NULL,
                category TEXT NOT NULL,
                priority TEXT NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                source_timestamp_ms INTEGER NOT NULL,
                sync_status TEXT NOT NULL,
                notification_state TEXT NOT NULL,
                notification_detail TEXT NOT NULL,
                retry_count INTEGER NOT NULL DEFAULT 0,
                last_sync_error TEXT,
                acknowledged INTEGER NOT NULL DEFAULT 0,
                acknowledged_by_uid TEXT,
                acknowledged_by_name TEXT,
                acknowledged_at_ms INTEGER,
                db_synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_alert_queue_sync ON alert_queue(sync_status, created_at_ms)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS displayed_notifications (
                event_id TEXT PRIMARY KEY,
                received_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            val hasDbSynced = db.rawQuery("PRAGMA table_info(alert_queue)", null).use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                var found = false
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0 && cursor.getString(nameIdx) == "db_synced") {
                        found = true
                        break
                    }
                }
                found
            }
            if (!hasDbSynced) {
                db.execSQL("ALTER TABLE alert_queue ADD COLUMN db_synced INTEGER NOT NULL DEFAULT 0")
            }
            db.execSQL(
                """
                UPDATE alert_queue
                SET db_synced = 1
                WHERE sync_status IN ('SYNCED_ALERT_ONLY', 'PARTIAL_DELIVERY', 'COMPLETED')
                """.trimIndent(),
            )
        }
    }

    companion object {
        private const val DATABASE_NAME = "flight80_offline_queue.db"
        private const val DATABASE_VERSION = 2
    }
}

/**
 * SQLite-backed durable local queue for offline-first monitoring alerts and notification deduplication.
 * Survives app restarts, process kills, sign-outs, and tablet reboots without external dependencies.
 */
class SqliteEventQueueStore private constructor(context: Context) : LocalEventQueueStore {
    private val dbHelper = Flight80SqliteHelper(context)

    @Synchronized
    override fun enqueueIfAbsent(record: SharedAlertRecord): Boolean {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("event_id", record.eventId)
            put("family_id", record.familyId)
            put("device_id", record.deviceId)
            put("device_owner_uid", record.deviceOwnerUid)
            put("category", record.category.name)
            put("priority", record.priority.name)
            put("title", record.title)
            put("description", record.description)
            put("created_at_ms", record.createdAtEpochMs)
            put("source_timestamp_ms", record.sourceTimestampEpochMs)
            put("sync_status", record.syncStatus.name)
            put("notification_state", record.notificationDeliveryState.name)
            put("notification_detail", record.notificationDetail)
            put("retry_count", record.retryCount)
            put("last_sync_error", record.lastSyncError)
            put("acknowledged", if (record.acknowledged) 1 else 0)
            put("acknowledged_by_uid", record.acknowledgedByUid)
            put("acknowledged_by_name", record.acknowledgedByName)
            put("acknowledged_at_ms", record.acknowledgedAtEpochMs)
            put("db_synced", if (record.dbSynced) 1 else 0)
        }
        val rowId = db.insertWithOnConflict("alert_queue", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        return rowId != -1L
    }

    @Synchronized
    override fun getPendingForSync(limit: Int): List<SharedAlertRecord> {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            """
            SELECT * FROM alert_queue
            WHERE sync_status IN (?, ?, ?, ?)
            ORDER BY created_at_ms ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(
                SyncStatus.PENDING.name,
                SyncStatus.FAILED.name,
                SyncStatus.SYNCED_ALERT_ONLY.name,
                SyncStatus.PARTIAL_DELIVERY.name,
                limit.toString(),
            ),
        )
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(readRecord(c))
                }
            }
        }
    }

    @Synchronized
    override fun getAllRecent(limit: Int): List<SharedAlertRecord> {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT * FROM alert_queue ORDER BY created_at_ms DESC LIMIT ?",
            arrayOf(limit.toString()),
        )
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(readRecord(c))
                }
            }
        }
    }

    @Synchronized
    override fun findByEventId(eventId: String): SharedAlertRecord? {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT * FROM alert_queue WHERE event_id = ? LIMIT 1",
            arrayOf(eventId),
        )
        return cursor.use { c ->
            if (c.moveToFirst()) readRecord(c) else null
        }
    }

    @Synchronized
    override fun markAlertSyncedInDb(eventId: String) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("db_synced", 1)
            put("sync_status", SyncStatus.SYNCED_ALERT_ONLY.name)
            putNull("last_sync_error")
        }
        db.update("alert_queue", values, "event_id = ?", arrayOf(eventId))
    }

    @Synchronized
    override fun markPartialDeliveryRetryable(eventId: String, detail: String) {
        val db = dbHelper.writableDatabase
        db.execSQL(
            """
            UPDATE alert_queue
            SET db_synced = 1,
                sync_status = ?,
                notification_state = ?,
                notification_detail = ?,
                retry_count = retry_count + 1,
                last_sync_error = ?
            WHERE event_id = ?
            """.trimIndent(),
            arrayOf(
                SyncStatus.PARTIAL_DELIVERY.name,
                NotificationDeliveryState.PARTIAL.name,
                detail.take(300),
                detail.take(300),
                eventId,
            ),
        )
    }

    @Synchronized
    override fun markSyncCompleted(
        eventId: String,
        deliveryState: NotificationDeliveryState,
        detail: String,
    ) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("db_synced", 1)
            put("sync_status", SyncStatus.COMPLETED.name)
            put("notification_state", deliveryState.name)
            put("notification_detail", detail)
            putNull("last_sync_error")
        }
        db.update("alert_queue", values, "event_id = ?", arrayOf(eventId))
    }

    @Synchronized
    override fun markSyncFailed(eventId: String, errorMessage: String) {
        val db = dbHelper.writableDatabase
        db.execSQL(
            """
            UPDATE alert_queue
            SET sync_status = ?, retry_count = retry_count + 1, last_sync_error = ?
            WHERE event_id = ?
            """.trimIndent(),
            arrayOf(SyncStatus.FAILED.name, errorMessage.take(300), eventId),
        )
    }

    @Synchronized
    override fun markAuthBlocked(eventId: String, errorMessage: String) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("sync_status", SyncStatus.AUTH_BLOCKED.name)
            put("last_sync_error", errorMessage.take(300))
        }
        db.update("alert_queue", values, "event_id = ?", arrayOf(eventId))
    }

    @Synchronized
    override fun requeueAuthBlocked(): Int {
        val db = dbHelper.writableDatabase
        var updated = 0
        db.beginTransaction()
        try {
            val valsPending = ContentValues().apply {
                put("sync_status", SyncStatus.PENDING.name)
                putNull("last_sync_error")
            }
            updated += db.update(
                "alert_queue",
                valsPending,
                "sync_status = ? AND db_synced = 0",
                arrayOf(SyncStatus.AUTH_BLOCKED.name),
            )
            val valsDbSynced = ContentValues().apply {
                put("sync_status", SyncStatus.SYNCED_ALERT_ONLY.name)
                putNull("last_sync_error")
            }
            updated += db.update(
                "alert_queue",
                valsDbSynced,
                "sync_status = ? AND db_synced = 1",
                arrayOf(SyncStatus.AUTH_BLOCKED.name),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return updated
    }

    @Synchronized
    override fun updateAcknowledgementFromCloud(
        eventId: String,
        acknowledged: Boolean,
        acknowledgedByUid: String?,
        acknowledgedByName: String?,
        acknowledgedAtEpochMs: Long?,
    ) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("acknowledged", if (acknowledged) 1 else 0)
            put("acknowledged_by_uid", acknowledgedByUid)
            put("acknowledged_by_name", acknowledgedByName)
            if (acknowledgedAtEpochMs != null) {
                put("acknowledged_at_ms", acknowledgedAtEpochMs)
            } else {
                putNull("acknowledged_at_ms")
            }
        }
        db.update("alert_queue", values, "event_id = ?", arrayOf(eventId))
    }

    @Synchronized
    override fun pendingCount(): Int {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT COUNT(*) FROM alert_queue WHERE sync_status != ?",
            arrayOf(SyncStatus.COMPLETED.name),
        )
        return cursor.use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    override fun markNotificationDisplayedIfNew(eventId: String, receivedAtEpochMs: Long): Boolean {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("event_id", eventId)
            put("received_at_ms", receivedAtEpochMs)
        }
        val rowId = db.insertWithOnConflict(
            "displayed_notifications",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        // Prune very old dedup rows beyond 500 entries
        db.execSQL(
            """
            DELETE FROM displayed_notifications
            WHERE event_id NOT IN (
                SELECT event_id FROM displayed_notifications
                ORDER BY received_at_ms DESC
                LIMIT 500
            )
            """.trimIndent(),
        )
        return rowId != -1L
    }

    private fun readRecord(c: android.database.Cursor): SharedAlertRecord {
        fun idx(col: String) = c.getColumnIndexOrThrow(col)
        val catName = c.getString(idx("category"))
        val prioName = c.getString(idx("priority"))
        val syncName = c.getString(idx("sync_status"))
        val notifName = c.getString(idx("notification_state"))
        val dbSyncedCol = c.getColumnIndex("db_synced")
        val dbSynced = if (dbSyncedCol >= 0) c.getInt(dbSyncedCol) == 1 else false

        return SharedAlertRecord(
            eventId = c.getString(idx("event_id")),
            familyId = c.getString(idx("family_id")),
            deviceId = c.getString(idx("device_id")),
            deviceOwnerUid = c.getString(idx("device_owner_uid")),
            category = runCatching { AlertCategory.valueOf(catName) }
                .getOrDefault(AlertCategory.MONITORING_PROCESSING_FAILURE),
            priority = runCatching { AlertPriority.valueOf(prioName) }
                .getOrDefault(AlertPriority.WARNING),
            title = c.getString(idx("title")),
            description = c.getString(idx("description")),
            createdAtEpochMs = c.getLong(idx("created_at_ms")),
            sourceTimestampEpochMs = c.getLong(idx("source_timestamp_ms")),
            syncStatus = runCatching { SyncStatus.valueOf(syncName) }
                .getOrDefault(SyncStatus.PENDING),
            notificationDeliveryState = runCatching { NotificationDeliveryState.valueOf(notifName) }
                .getOrDefault(NotificationDeliveryState.PENDING),
            notificationDetail = c.getString(idx("notification_detail")).orEmpty(),
            retryCount = c.getInt(idx("retry_count")),
            lastSyncError = c.getString(idx("last_sync_error")),
            acknowledged = c.getInt(idx("acknowledged")) == 1,
            acknowledgedByUid = c.getString(idx("acknowledged_by_uid")),
            acknowledgedByName = c.getString(idx("acknowledged_by_name")),
            acknowledgedAtEpochMs = if (c.isNull(idx("acknowledged_at_ms"))) null else c.getLong(idx("acknowledged_at_ms")),
            dbSynced = dbSynced,
        )
    }

    companion object {
        @Volatile
        private var instance: SqliteEventQueueStore? = null

        fun getInstance(context: Context): SqliteEventQueueStore =
            instance ?: synchronized(this) {
                instance ?: SqliteEventQueueStore(context).also { instance = it }
            }
    }
}

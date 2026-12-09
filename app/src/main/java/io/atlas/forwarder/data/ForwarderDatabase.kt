package io.atlas.forwarder.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** Outgoing event waiting for batch upload. */
@Entity(
    tableName = "pending_events",
    indices = [Index(value = ["postedAt"], name = "index_pending_events_postedAt")],
)
data class PendingEvent(
    @PrimaryKey val clientEventId: String,
    val kind: String,
    val sourceKey: String,
    val title: String?,
    val text: String,
    val postedAt: Long,
    val simSlot: Int?,
    val attempts: Int = 0,
    val lastError: String? = null,
    val createdAt: Long,
)

/** Local history record of captured events. */
@Entity(
    tableName = "captured_events",
    indices = [Index(value = ["capturedAt"], name = "index_captured_events_capturedAt")],
)
data class CapturedEvent(
    @PrimaryKey val clientEventId: String,
    val kind: String,
    val sourceKey: String,
    val title: String?,
    val text: String,
    val postedAt: Long,
    val capturedAt: Long,
    val status: String,
) {
    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_SENT = "sent"
        const val STATUS_REJECTED = "rejected"
    }
}

@Dao
interface PendingEventDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(event: PendingEvent): Long

    @Query("SELECT * FROM pending_events ORDER BY postedAt ASC, createdAt ASC LIMIT :limit")
    suspend fun oldest(limit: Int): List<PendingEvent>

    @Query("SELECT COUNT(*) FROM pending_events")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM pending_events")
    fun observeCount(): Flow<Int>

    @Query("DELETE FROM pending_events WHERE clientEventId IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM pending_events")
    suspend fun deleteAll()
}

@Dao
interface CapturedEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(event: CapturedEvent)

    @Query("SELECT * FROM captured_events ORDER BY capturedAt DESC, clientEventId DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<CapturedEvent>>

    @Query("SELECT COUNT(*) FROM captured_events")
    suspend fun countAll(): Int

    @Query("SELECT COUNT(*) FROM captured_events WHERE capturedAt >= :sinceMillis")
    fun observeCountSince(sinceMillis: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM captured_events WHERE capturedAt >= :sinceMillis")
    suspend fun countSince(sinceMillis: Long): Int

    @Query("SELECT COUNT(*) FROM captured_events WHERE capturedAt >= :sinceMillis AND status = :status")
    fun observeCountSinceWithStatus(sinceMillis: Long, status: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM captured_events WHERE capturedAt >= :sinceMillis AND status = :status")
    suspend fun countSinceWithStatus(sinceMillis: Long, status: String): Int

    @Query("UPDATE captured_events SET status = :status WHERE clientEventId IN (:ids)")
    suspend fun updateStatus(ids: List<String>, status: String)

    @Query(
        "DELETE FROM captured_events WHERE clientEventId IN (" +
            "SELECT clientEventId FROM captured_events ORDER BY capturedAt ASC, clientEventId ASC LIMIT :excess)"
    )
    suspend fun deleteOldest(excess: Int)

    @Query("DELETE FROM captured_events WHERE capturedAt < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM captured_events")
    suspend fun deleteAll()
}

@Database(
    entities = [PendingEvent::class, CapturedEvent::class],
    version = 2,
    exportSchema = true,
)
abstract class ForwarderDatabase : RoomDatabase() {
    abstract fun pendingEvents(): PendingEventDao
    abstract fun capturedEvents(): CapturedEventDao

    companion object {
        const val DB_NAME = "forwarder.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `captured_events` (" +
                        "`clientEventId` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, " +
                        "`sourceKey` TEXT NOT NULL, " +
                        "`title` TEXT, " +
                        "`text` TEXT NOT NULL, " +
                        "`postedAt` INTEGER NOT NULL, " +
                        "`capturedAt` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, " +
                        "PRIMARY KEY(`clientEventId`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_captured_events_capturedAt` " +
                        "ON `captured_events` (`capturedAt`)"
                )
            }
        }

        fun create(context: Context): ForwarderDatabase =
            Room.databaseBuilder(context.applicationContext, ForwarderDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}

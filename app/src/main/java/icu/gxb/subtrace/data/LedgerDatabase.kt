package icu.gxb.subtrace.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "ledger_revisions",
    indices = [Index("position", unique = true), Index("actorId", "sequence", unique = true)],
)
internal data class LedgerRevisionRow(
    @PrimaryKey val id: String,
    val position: Long,
    val actorId: String,
    val sequence: Long,
    val payload: String,
)

@Entity(tableName = "ledger_metadata")
internal data class LedgerMetadataRow(
    @PrimaryKey val id: Int = 0,
    val datasetId: String,
    val installationId: String,
    val writerId: String,
    val headId: String? = null,
)

@Entity(tableName = "ledger_snapshot_objects", primaryKeys = ["hash", "part"])
internal data class SnapshotObjectRow(val hash: String, val part: Int, val bytes: ByteArray)

@Dao
internal interface LedgerDao {
    @Query("SELECT headId FROM ledger_metadata WHERE id = 0")
    fun observeHead(): Flow<String?>

    @Query(REVISION_PARTS)
    suspend fun revisionPartsAfter(position: Long): List<RevisionPart>

    @Query("SELECT id, position FROM ledger_revisions ORDER BY position DESC LIMIT 1")
    suspend fun latestRevision(): RevisionHead?

    @Query("SELECT position FROM ledger_revisions WHERE id = :revisionId")
    suspend fun positionOf(revisionId: String): Long?

    @Query("UPDATE ledger_metadata SET headId = :headId WHERE id = 0")
    suspend fun setHead(headId: String)

    @Query("SELECT id FROM ledger_revisions WHERE position = :position")
    suspend fun revisionIdAt(position: Long): String?

    @Query("SELECT MAX(sequence) FROM ledger_revisions WHERE actorId = :actorId")
    suspend fun maxSequence(actorId: String): Long?

    @Insert
    suspend fun insertRevisions(revisions: List<LedgerRevisionRow>)

    @Query("DELETE FROM ledger_revisions")
    suspend fun deleteRevisions()

    @Query("SELECT * FROM ledger_metadata WHERE id = 0")
    suspend fun metadata(): LedgerMetadataRow?

    @Upsert
    suspend fun putMetadata(metadata: LedgerMetadataRow)
}

internal data class RevisionHead(val id: String, val position: Long)
internal data class RevisionPart(val position: Long, val bytes: ByteArray)

// Android 的 CursorWindow 对单行大小有限制。每行传递独立的字节区间，合并后再解码 UTF-8。
private const val REVISION_PARTS = """
    WITH RECURSIVE parts(position, offset, size) AS (
        SELECT position, 0, length(CAST(payload AS BLOB)) FROM ledger_revisions WHERE position > :position
        UNION ALL
        SELECT position, offset + 262144, size FROM parts WHERE offset + 262144 < size
    )
    SELECT parts.position AS position, substr(CAST(r.payload AS BLOB), parts.offset + 1, 262144) AS bytes
    FROM parts JOIN ledger_revisions r ON r.position = parts.position
    ORDER BY parts.position, parts.offset
"""

@Database(
    entities = [LedgerRevisionRow::class, LedgerMetadataRow::class, SnapshotObjectRow::class],
    version = 2,
    exportSchema = true,
)
internal abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao

    companion object {
        val SNAPSHOT_MIGRATION = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ledger_metadata ADD COLUMN headId TEXT")
                db.execSQL("CREATE TABLE ledger_snapshot_objects (hash TEXT NOT NULL, part INTEGER NOT NULL, " +
                    "bytes BLOB NOT NULL, PRIMARY KEY(hash, part))")
                val objects = SnapshotObjects(db)
                var parent: SnapshotCommit? = null
                var position = 0L
                val last = db.query("SELECT MAX(position) FROM ledger_revisions").use { rows ->
                    rows.moveToFirst()
                    rows.getLong(0)
                }
                while (position < last) {
                    position++
                    val old = ledgerJson.decodeFromString<RecordedRevision>(objects.revisionPayload(position))
                    val commit = objects.write(old, parent)
                    db.execSQL("UPDATE ledger_revisions SET payload = ? WHERE position = ?",
                        arrayOf<Any>(ledgerJson.encodeToString(commit), position))
                    parent = commit
                }
                db.execSQL("UPDATE ledger_metadata SET headId = ?", arrayOf(parent?.metadata?.id))
            }
        }
    }
}

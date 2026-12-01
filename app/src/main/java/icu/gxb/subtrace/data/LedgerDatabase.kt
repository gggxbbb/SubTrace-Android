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
)

@Dao
internal interface LedgerDao {
    @Query("SELECT * FROM ledger_revisions ORDER BY position")
    fun observeRevisions(): Flow<List<LedgerRevisionRow>>

    @Query("SELECT * FROM ledger_revisions ORDER BY position")
    suspend fun revisions(): List<LedgerRevisionRow>

    @Query("SELECT * FROM ledger_revisions ORDER BY position DESC LIMIT 1")
    suspend fun latestRevision(): LedgerRevisionRow?

    @Query("SELECT id FROM ledger_revisions WHERE position = :position")
    suspend fun revisionIdAt(position: Long): String?

    @Query("SELECT * FROM ledger_revisions WHERE position > :position ORDER BY position")
    suspend fun revisionsAfter(position: Long): List<LedgerRevisionRow>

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

@Database(
    entities = [LedgerRevisionRow::class, LedgerMetadataRow::class],
    version = 1,
    exportSchema = true,
)
internal abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
}

package icu.gxb.subtrace.data

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

@Serializable
internal data class SnapshotChange(val record: RecordRef, val before: String?, val after: String?)

@Serializable
internal data class SnapshotCommit(
    val metadata: RecordedRevision,
    val root: String,
    val changes: List<SnapshotChange>,
    val mayContainLegacyCategories: Boolean,
)

private const val CHUNK_BYTES = 262144
private const val HEX = "0123456789abcdef"

private fun digest(bytes: ByteArray): String = buildString(64) {
    for (byte in MessageDigest.getInstance("SHA-256").digest(bytes)) {
        val value = byte.toInt() and 255
        append(HEX[value ushr 4])
        append(HEX[value and 15])
    }
}

private fun JsonElement.canonical(): JsonElement = when (this) {
    is JsonObject -> JsonObject(toSortedMap().mapValues { it.value.canonical() })
    is JsonArray -> JsonArray(map { it.canonical() })
    else -> this
}

private fun RecordRef.bucket() = "${kind.name}/${digest(id.encodeToByteArray()).first()}"

// 根索引按记录类型和标识哈希的首位分组，修改一项时仅重写对应分组和根索引。
internal class SnapshotObjects(private val db: SupportSQLiteDatabase) {
    fun write(revision: RecordedRevision, parent: SnapshotCommit?): SnapshotCommit {
        val root = parent?.let { index(it.root) }.orEmpty().toMutableMap()
        val changes = mutableMapOf<RecordRef, SnapshotChange>()
        val rawRestore = revision.action == RevisionAction.RESTORE || revision.action == RevisionAction.RESTORE_BACKUP
        val usesStableCategories = revision.version >= 5 && !rawRestore
        val implicit = if (usesStableCategories && parent?.mayContainLegacyCategories == true) {
            val previous = records(parent.root)
            recordChanges(previous, previous.withCategoryIdentities())
        } else emptyList()
        val paths = (implicit + revision.changes).groupBy { it.record.bucket() }
        for ((bucket, rows) in paths) {
            val entries = root[bucket]?.let(::index).orEmpty().toMutableMap()
            for (change in rows) {
                val before = entries[change.record.id]
                val after = change.after?.let { put("record", it.canonical().toString()) }
                if (after == null) entries.remove(change.record.id) else entries[change.record.id] = after
                changes[change.record] = SnapshotChange(change.record, before, after)
            }
            if (entries.isEmpty()) root.remove(bucket) else root[bucket] = putIndex("bucket", entries)
        }
        return SnapshotCommit(revision.copy(changes = emptyList()), putIndex("root", root),
            revision.changes.map { changes.getValue(it.record) }, !usesStableCategories)
    }

    fun records(rootHash: String): Map<RecordRef, JsonObject> {
        val root = index(rootHash)
        val buckets = load(root.values)
        val entries = buildMap<RecordRef, String> {
            for ((path, bucketHash) in root) {
                val kind = RecordKind.valueOf(path.substringBefore('/'))
                for ((id, hash) in decodeIndex(buckets.getValue(bucketHash))) put(RecordRef(kind, id), hash)
            }
        }
        val objects = load(entries.values)
        return entries.mapValues { (_, hash) -> ledgerJson.parseToJsonElement(objects.getValue(hash)).jsonObject }
    }

    fun journal(commits: List<SnapshotCommit>): List<RecordedRevision> {
        val objects = load(commits.flatMap { commit -> commit.changes.mapNotNull { it.after } })
        return commits.map { commit ->
            commit.metadata.copy(changes = commit.changes.map { change ->
                RecordedChange(change.record, change.after?.let { ledgerJson.parseToJsonElement(objects.getValue(it)).jsonObject })
            })
        }
    }

    fun history(commits: List<SnapshotCommit>): List<Revision> {
        val objects = load(commits.flatMap { commit -> commit.changes.flatMap { listOfNotNull(it.before, it.after) } })
        return commits.asReversed().map { commit ->
            commit.metadata.publicRevision(commit.changes.map { change ->
                val kind = when {
                    change.before == null -> ChangeKind.ADDED
                    change.after == null -> ChangeKind.DELETED
                    else -> ChangeKind.UPDATED
                }
                RecordDiff(change.record, kind, change.before?.let(objects::getValue), change.after?.let(objects::getValue))
            })
        }
    }

    fun commitAt(position: Long): SnapshotCommit = ledgerJson.decodeFromString(revisionPayload(position))

    fun revisionPayload(position: Long): String {
        val sql = """WITH RECURSIVE parts(offset, size) AS (
            SELECT 0, length(CAST(payload AS BLOB)) FROM ledger_revisions WHERE position = ?
            UNION ALL SELECT offset + $CHUNK_BYTES, size FROM parts WHERE offset + $CHUNK_BYTES < size
        ) SELECT substr(CAST(payload AS BLOB), offset + 1, $CHUNK_BYTES)
          FROM parts JOIN ledger_revisions ON position = ? ORDER BY offset"""
        return db.query(sql, arrayOf(position, position)).use { rows ->
            require(rows.moveToFirst()) { "找不到所选历史版本" }
            val bytes = ByteArrayOutputStream()
            do {
                bytes.write(rows.getBlob(0))
            } while (rows.moveToNext())
            bytes.toByteArray().decodeToString()
        }
    }

    private fun putIndex(type: String, values: Map<String, String>): String =
        put(type, ledgerJson.encodeToString<Map<String, String>>(values.toSortedMap()))

    private fun index(hash: String): Map<String, String> = decodeIndex(load(listOf(hash)).getValue(hash))

    private fun decodeIndex(contents: String): Map<String, String> = ledgerJson.decodeFromString(contents)

    private fun put(type: String, contents: String): String {
        val bytes = contents.encodeToByteArray()
        val hash = digest(type.encodeToByteArray() + byteArrayOf(0) + bytes)
        val exists = db.query("SELECT 1 FROM ledger_snapshot_objects WHERE hash = ? AND part = 0", arrayOf(hash))
            .use { it.moveToFirst() }
        if (!exists) {
            db.compileStatement("INSERT INTO ledger_snapshot_objects (hash, part, bytes) VALUES (?, ?, ?)").use { insert ->
                insert.bindString(1, hash)
                for (offset in bytes.indices step CHUNK_BYTES) {
                    insert.bindLong(2, (offset / CHUNK_BYTES).toLong())
                    insert.bindBlob(3, bytes.copyOfRange(offset, minOf(offset + CHUNK_BYTES, bytes.size)))
                    insert.executeInsert()
                }
            }
        }
        return hash
    }

    private fun load(hashes: Collection<String>): Map<String, String> = buildMap {
        for (batch in hashes.distinct().chunked(500)) {
            val params = batch.joinToString(",") { "?" }
            val sql = "SELECT hash, bytes FROM ledger_snapshot_objects WHERE hash IN ($params) ORDER BY hash, part"
            db.query(sql, batch.toTypedArray()).use { rows ->
                var hash: String? = null
                val bytes = ByteArrayOutputStream()
                while (rows.moveToNext()) {
                    val next = rows.getString(0)
                    if (hash != next) {
                        hash?.let { put(it, bytes.toByteArray().decodeToString()) }
                        hash = next
                        bytes.reset()
                    }
                    bytes.write(rows.getBlob(1))
                }
                hash?.let { put(it, bytes.toByteArray().decodeToString()) }
            }
            check(batch.all(::containsKey)) { "账本快照缺少对象" }
        }
    }
}

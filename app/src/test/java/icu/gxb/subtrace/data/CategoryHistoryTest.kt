package icu.gxb.subtrace.data

import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.createCategory
import icu.gxb.subtrace.domain.moveCategoryMembers
import icu.gxb.subtrace.domain.renameCategory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class CategoryHistoryTest {
    @Test
    fun opensLegacyCategoriesAndPreservesTheirIdentityAfterBackupRestoration() {
        val actor = UUID.randomUUID().toString()
        val member = Subscription("member", "订阅", "学习", startDay = 1)
        val ref = RecordRef(RecordKind.SUBSCRIPTION, member.id)
        val legacy = mapOf(ref to ledgerJson.encodeToJsonElement(member).jsonObject)
        val revisions = mutableListOf<RecordedRevision>()
        fun append(version: Int, changes: List<RecordedChange>, action: RevisionAction = RevisionAction.UPDATE,
                   restoredFrom: String? = null): String {
            val revision = RecordedRevision(version, UUID.randomUUID().toString(), actor, revisions.size + 1L,
                listOfNotNull(revisions.lastOrNull()?.id), revisions.size + 1L, "整理分类", restoredFrom, changes, action)
            revisions += revision
            return revision.id
        }
        val first = append(4, recordChanges(emptyMap(), legacy))
        val original = revisions.recordsAt(first).toState()
        val study = original.categories.values.single()
        val work = SubscriptionCategory(UUID.randomUUID().toString(), "工作")
        val moved = original.createCategory(work).moveCategoryMembers(study, work, setOf(member.id)).toRecords()
        append(5, recordChanges(original.toRecords(), moved))
        assertEquals(moved, revisions.replay(validate = true).records)
        assertEquals(study, revisions.replay().records.toState().categories[study.id])
        append(5, recordChanges(moved, legacy), RevisionAction.RESTORE_BACKUP, first)
        val renamed = original.renameCategory(study, "个人学习")
        append(5, recordChanges(original.toRecords(), renamed.toRecords()))

        val backup = BackupArchive(5, UUID.randomUUID().toString(), 5, revisions.last().id, revisions)
        val exported = ledgerJson.encodeToString(backup)
        val imported = validateBackup(ledgerJson.decodeFromString<BackupArchive>(exported))
        assertEquals(renamed, imported.records.toState())
        assertEquals(study.id, imported.records.toState().subscriptions.getValue(member.id).categoryId)
        assertEquals(legacy, imported.archive.revisions.recordsAt(first))

        val last = revisions.last()
        val invalid = last.changes.map { change ->
            if (change.record == ref) change.copy(after = JsonObject(change.after!! - "categoryId")) else change
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateBackup(backup.copy(revisions = revisions.dropLast(1) + last.copy(changes = invalid)))
        }
    }
}

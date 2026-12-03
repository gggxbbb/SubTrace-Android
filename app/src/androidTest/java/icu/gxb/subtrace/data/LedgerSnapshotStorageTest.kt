package icu.gxb.subtrace.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.createCategory
import icu.gxb.subtrace.domain.removeCategory
import icu.gxb.subtrace.domain.renameCategory
import icu.gxb.subtrace.domain.saveFieldTemplate
import icu.gxb.subtrace.domain.saveSubscription
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerSnapshotStorageTest {
    @Test
    fun restoringOneSubscriptionRestoresItsMissingTemplateAndValues() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        LedgerStore(database, newId()).use { store ->
            val first = Subscription("reading", "期刊", startDay = 20_000)
            store.update("登记期刊") { it.saveSubscription(first, null, null) }
            val opening = store.history.first().first().id
            val template = FieldTemplate("server", "服务器", listOf(FieldDefinition("region", "区域", FieldType.TEXT)))
            val server = Subscription("server", "主机", startDay = 20_000, templateId = template.id,
                fieldValues = mapOf(template.id to mapOf("region" to "香港")))
            store.update("登记服务器") { it.saveFieldTemplate(template, null).saveSubscription(server, null, null) }
            val beforeRestore = store.history.first().first().id
            store.restore(store.previewRestore(opening))
            val reference = RecordRef(RecordKind.SUBSCRIPTION, server.id)
            val preview = store.previewRestore(beforeRestore, reference)
            assertEquals(setOf(reference, RecordRef(RecordKind.FIELD_TEMPLATE, template.id)), preview.changes.map(RecordDiff::record).toSet())
            store.restore(preview)
            val current = store.state.first()
            assertEquals(template, current.fieldTemplates.getValue(template.id))
            assertEquals(server, current.subscriptions.getValue(server.id))
        }
    }

    @Test
    fun restoringOneCategoryOrMemberPreviewsAffectedNamesAndKeepsOtherMemberships() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        LedgerStore(database, newId()).use { store ->
            val study = SubscriptionCategory(newId(), "学习")
            val first = Subscription("first", "课程", startDay = 20_700, categoryId = study.id, category = study.name)
            val second = first.copy(id = "second", name = "期刊")
            val category = RecordRef(RecordKind.CATEGORY, study.id)
            val member = RecordRef(RecordKind.SUBSCRIPTION, first.id)
            val other = RecordRef(RecordKind.SUBSCRIPTION, second.id)
            store.update("两项订阅归入学习") { it.copy(categories = mapOf(study.id to study),
                subscriptions = listOf(first, second).associateBy(Subscription::id)) }
            val opened = store.history.first().single().id
            store.update("更名为工作") { it.renameCategory(study, "工作") }
            store.update("更改课程名称") { it.copy(subscriptions = it.subscriptions +
                (first.id to it.subscriptions.getValue(first.id).copy(name = "新课程"))) }
            val memberPreview = store.previewRestore(opened, member)
            assertEquals(listOf(member), memberPreview.changes.map { it.record })
            store.restore(memberPreview)
            assertEquals("工作", store.state.first().subscriptions.getValue(first.id).category)
            val categoryPreview = store.previewRestore(opened, category)
            assertEquals(setOf(category, member, other), categoryPreview.changes.map { it.record }.toSet())
            store.restore(categoryPreview)
            assertEquals(listOf(study.name, study.name), store.state.first().subscriptions.values.map { it.category })
            store.update("移除学习") { it.removeCategory(study, null, setOf(first.id, second.id)) }
            val reattach = store.previewRestore(opened, member)
            assertEquals(setOf(member, category), reattach.changes.map { it.record }.toSet())
            store.restore(reattach)
            val recovered = store.state.first()
            assertEquals(study, recovered.categories.getValue(study.id))
            assertEquals(study.id, recovered.subscriptions.getValue(first.id).categoryId)
            assertEquals(null, recovered.subscriptions.getValue(second.id).categoryId)
            store.update("建立同名分类") { it.removeCategory(study, null, setOf(first.id))
                .createCategory(SubscriptionCategory(newId(), study.name)) }
            val before = store.snapshot.first()
            for (ref in listOf(category, member)) {
                val conflict = runCatching { store.previewRestore(opened, ref) }.exceptionOrNull()
                assertEquals("请先重命名当前同名分类「学习」", conflict?.message)
            }
            assertEquals(before, store.snapshot.first())
        }
    }

    @Test
    fun migrationAndBackupImportResolveTheSameVersionsAndShareSnapshotObjects() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "snapshot-migration-${newId()}.db"
        val actor = newId()
        val dataset = newId()
        val first = Subscription("music", "音乐", category = "学习", startDay = 20_700)
        val other = Subscription("games", "游戏", startDay = 20_700)
        val music = RecordRef(RecordKind.SUBSCRIPTION, first.id)
        fun oldPayload(sub: Subscription) = JsonObject(ledgerJson.encodeToJsonElement(sub).jsonObject - "categoryId")
        val opening = RecordedRevision(4, newId(), actor, 1, emptyList(), 10, "开通订阅", null,
            listOf(RecordedChange(music, oldPayload(first)),
                RecordedChange(RecordRef(RecordKind.SUBSCRIPTION, other.id), oldPayload(other))), RevisionAction.UPDATE)
        val renamed = opening.copy(id = newId(), sequence = 2, parents = listOf(opening.id), occurredAt = 20,
            description = "更名", changes = listOf(RecordedChange(music, oldPayload(first.copy(name = "音乐会员")))))
        val archive = BackupArchive(4, dataset, 30, renamed.id, listOf(opening, renamed))
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE ledger_metadata (id INTEGER NOT NULL PRIMARY KEY, datasetId TEXT NOT NULL, " +
                    "installationId TEXT NOT NULL, writerId TEXT NOT NULL)")
                db.execSQL("CREATE TABLE ledger_revisions (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, " +
                    "actorId TEXT NOT NULL, sequence INTEGER NOT NULL, payload TEXT NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX index_ledger_revisions_position ON ledger_revisions(position)")
                db.execSQL("CREATE UNIQUE INDEX index_ledger_revisions_actorId_sequence ON ledger_revisions(actorId, sequence)")
                db.execSQL("INSERT INTO ledger_metadata VALUES (0, ?, ?, ?)", arrayOf(dataset, actor, actor))
                for ((index, revision) in archive.revisions.withIndex()) {
                    db.execSQL("INSERT INTO ledger_revisions VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any>(revision.id, index + 1, actor, revision.sequence, ledgerJson.encodeToString(revision)))
                }
                db.version = 1
            }
            val database = Room.databaseBuilder(context, LedgerDatabase::class.java, name)
                .addMigrations(LedgerDatabase.SNAPSHOT_MIGRATION).build()
            LedgerStore(database, actor).use { migrated ->
                val sql = database.openHelper.readableDatabase
                val objects = SnapshotObjects(sql)
                val original = objects.commitAt(1)
                val changed = objects.commitAt(2)
                assertNotEquals(original.root, changed.root)
                assertEquals(original.changes.first().after, changed.changes.single().before)
                assertEquals(first.name, migrated.snapshotAt(opening.id).subscriptions.getValue(first.id).name)
                assertEquals("音乐会员", migrated.state.first().subscriptions.getValue(first.id).name)
                val unchanged = migrated.previewRestore(opening.id, RecordRef(RecordKind.SUBSCRIPTION, other.id))
                assertEquals(emptyList<RecordDiff>(), unchanged.changes)
                val oldBackup = migrated.parseBackup(ledgerJson.encodeToString(archive))
                assertEquals(ImportKind.CURRENT, migrated.previewImport(oldBackup).kind)
                assertEquals(archive.revisions, migrated.parseBackup(migrated.exportBackup()).archive.revisions)
                val second = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
                LedgerStore(second, newId()).use { imported ->
                    imported.applyImport(imported.previewImport(oldBackup))
                    val importedObjects = SnapshotObjects(second.openHelper.readableDatabase)
                    assertEquals(original.root, importedObjects.commitAt(1).root)
                    assertEquals(changed.root, importedObjects.commitAt(2).root)
                    assertEquals(migrated.snapshot.first(), imported.snapshot.first())
                }
                fun objectCount() = sql.query("SELECT COUNT(DISTINCT hash) FROM ledger_snapshot_objects").use {
                    it.moveToFirst()
                    it.getLong(0)
                }
                val count = objectCount()
                migrated.restore(migrated.previewRestore(opening.id))
                assertEquals(original.root, objects.commitAt(3).root)
                assertEquals(count, objectCount())
                assertEquals("学习", migrated.state.first().categories.values.single().name)
                migrated.update("修改另一项订阅") {
                    it.copy(subscriptions = it.subscriptions + (other.id to other.copy(name = "娱乐")))
                }
                assertEquals(listOf(other.id), migrated.history.first().first().changes.map { it.record.id })
                val finalState = migrated.state.first()
                assertEquals(finalState, migrated.parseBackup(migrated.exportBackup()).records.toState())
                assertEquals(first.name, migrated.snapshotAt(opening.id).subscriptions.getValue(first.id).name)
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }
}

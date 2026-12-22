package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerRepositoryTest {
    @Test fun confirmedTransactionsPersistAndStalePreviewsCannotCreateDuplicateFacts() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val path = directory.resolve("ledger.jsonl")
        val writer = LedgerId(newId())
        val store = LedgerRepository(path, writer)
        store.open()
        val first = ready(store)
        val subscription = LedgerId(newId())
        val event = event(SubscriptionCreate(subscription, SubscriptionProfile("影音", BusinessDate("2027-01-01"))))
        val prepared = requireNotNull(store.preview("添加订阅", day, listOf(event)))
        val stale = requireNotNull(store.preview("添加分类", day, listOf(event(CategoryCreate(LedgerId(newId()), "娱乐")))))
        val head = store.commit(prepared)
        assertEquals(head, store.commit(prepared))
        assertEquals("影音", ready(store).ledger.subscriptions.getValue(subscription).profile.name)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.commit(stale) } }
        val reopened = LedgerRepository(path, writer)
        reopened.open()
        assertEquals(head, ready(reopened).ledger.facts.head)
        assertEquals(2, ready(reopened).inspection.revisions.size)
        assertTrue(reopened.snapshotAt(requireNotNull(first.ledger.facts.head)).subscriptions.isEmpty())
        val revert = requireNotNull(reopened.previewRevert(head, day))
        reopened.commit(revert)
        assertTrue(ready(reopened).ledger.subscriptions.isEmpty())
        val restore = requireNotNull(reopened.previewRestore(head, day))
        reopened.commit(restore)
        assertEquals("影音", ready(reopened).ledger.subscriptions.getValue(subscription).profile.name)
        assertEquals(4, ready(reopened).inspection.revisions.size)
        directory.deleteRecursively()
        Unit
    }

    @Test fun suspectedCredentialsRequireConfirmationBoundToCurrentPreview() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val store = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
        store.open()
        val event = event(SubscriptionCreate(LedgerId(newId()), SubscriptionProfile("测试订阅", BusinessDate("2027-01-01"),
            note = "password=sample-test-secret")))
        val prepared = requireNotNull(store.preview("登记订阅", day, listOf(event)))
        assertTrue(prepared.credentials.isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.commit(prepared) } }
        assertEquals(1, ready(store).inspection.revisions.size)
        assertNotNull(store.commit(prepared, credentialsConfirmed = true))
        assertEquals(2, ready(store).inspection.revisions.size)
        directory.deleteRecursively()
        Unit
    }

    @Test fun validatedBackupSupportsIndependentBranchesAndExplicitMerge() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}").apply { mkdirs() }
        val first = LedgerRepository(directory.resolve("first.jsonl"), LedgerId(newId()))
        val second = LedgerRepository(directory.resolve("second.jsonl"), LedgerId(newId()))
        first.open()
        second.open()
        val common = first.exportBackup(directory.resolve("common.jsonl"))
        val replace = second.previewImport(common, day)
        assertEquals(LedgerImportKind.FRESH, replace.kind)
        second.applyImport(replace)
        val local = LedgerId(newId())
        val remote = LedgerId(newId())
        first.commit(requireNotNull(first.preview("添加分类", day, listOf(event(CategoryCreate(local, "影音"))))))
        second.commit(requireNotNull(second.preview("添加分类", day, listOf(event(CategoryCreate(remote, "工具"))))))
        val incoming = second.exportBackup(directory.resolve("incoming.jsonl"))
        val merge = first.previewImport(incoming, day)
        assertEquals(LedgerImportKind.DIVERGED, merge.kind)
        assertTrue(merge.conflicts.isEmpty())
        first.applyImport(merge)
        assertEquals(setOf(local, remote), ready(first).ledger.categories.keys)
        val merged = first.exportBackup(directory.resolve("merged.jsonl"))
        val forward = second.previewImport(merged, day)
        assertEquals(LedgerImportKind.FORWARD, forward.kind)
        second.applyImport(forward)
        assertEquals(ready(first).ledger.facts.head, ready(second).ledger.facts.head)
        assertEquals(ready(first).ledger.categories, ready(second).ledger.categories)
        val replacement = LedgerRepository(directory.resolve("replacement.jsonl"), LedgerId(newId()))
        replacement.open()
        val different = first.previewImport(replacement.exportBackup(directory.resolve("replacement-backup.jsonl")), day)
        assertEquals(LedgerImportKind.DIFFERENT, different.kind)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { first.applyImport(different) } }
        first.applyImport(first.safetyBackup(different, directory.resolve("safety.jsonl")))
        assertTrue(ready(first).ledger.categories.isEmpty())
        directory.deleteRecursively()
        Unit
    }

    @Test fun historyChecksAFieldValueAgainstItsHistoricalNames() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}").apply { mkdirs() }
        val repository = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
        repository.open()
        val template = FieldTemplate(newId(), "服务器", listOf(FieldDefinition(newId(), "备注", FieldType.TEXT)))
        val field = template.fields.single()
        val defined = event(TemplateDefine(template))
        val subscription = LedgerId(newId())
        val saved = requireNotNull(repository.preview("登记服务", day, listOf(defined,
            event(SubscriptionCreate(subscription, SubscriptionProfile("服务", BusinessDate(day.toString())))),
            event(TemplateSelect(subscription, template.id)), event(FieldValue(subscription, template.id, field.id, "sample-local-value")))))
        repository.commit(saved)
        val labeled = template.copy(fields = listOf(field.copy(name = "API 密钥")))
        val renamed = event(TemplateEdit(labeled, LedgerId(defined.id)))
        val labelPreview = requireNotNull(repository.preview("更改字段名称", day, listOf(renamed)))
        assertEquals(setOf("自定义字段 · API 密钥"), labelPreview.credentials)
        repository.commit(labelPreview, credentialsConfirmed = true)
        val reset = requireNotNull(repository.preview("恢复字段名称", day, listOf(event(TemplateEdit(template, LedgerId(renamed.id))))))
        repository.commit(reset, credentialsConfirmed = true)
        val backup = repository.exportBackup(directory.resolve("backup.jsonl"))
        assertEquals(setOf("自定义字段 · API 密钥"), backupCredentials(backup))
        directory.deleteRecursively()
        Unit
    }

    @Test fun mergeCombinesIndependentProfileChangesAndRequiresSameFieldResolution() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}").apply { mkdirs() }
        val local = LedgerRepository(directory.resolve("local.jsonl"), LedgerId(newId()))
        val incoming = LedgerRepository(directory.resolve("incoming.jsonl"), LedgerId(newId()))
        local.open()
        incoming.open()
        val subscription = LedgerId(newId())
        local.commit(requireNotNull(local.preview("登记", day, listOf(event(SubscriptionCreate(subscription,
            SubscriptionProfile("影音", BusinessDate(day.toString()))))))))
        incoming.applyImport(incoming.previewImport(local.exportBackup(directory.resolve("common.jsonl")), day))
        suspend fun edit(repository: LedgerRepository, change: (SubscriptionProfile) -> SubscriptionProfile) {
            val record = ready(repository).ledger.subscriptions.getValue(subscription)
            val preview = requireNotNull(repository.preview("修改", day, listOf(event(SubscriptionEdit(subscription, record.profileVersion, change(record.profile))))))
            repository.commit(preview)
        }
        edit(local) { it.copy(name = "视频") }
        edit(incoming) { it.copy(note = "年度套餐") }
        val first = local.previewImport(incoming.exportBackup(directory.resolve("independent.jsonl")), day)
        assertTrue(first.conflicts.isEmpty())
        local.applyImport(first)
        assertEquals("视频", ready(local).ledger.subscriptions.getValue(subscription).profile.name)
        assertEquals("年度套餐", ready(local).ledger.subscriptions.getValue(subscription).profile.note)
        incoming.applyImport(incoming.previewImport(local.exportBackup(directory.resolve("merged.jsonl")), day))
        edit(local) { it.copy(name = "本机名称", remindDays = listOf(2, 1)) }
        edit(incoming) { it.copy(name = "备份名称", note = "续费套餐") }
        val source = incoming.exportBackup(directory.resolve("conflicting.jsonl"))
        val conflict = local.previewImport(source, day)
        assertEquals(setOf("name"), conflict.conflicts.single().fields)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { local.applyImport(conflict) } }
        val resolved = local.previewImport(source, day, mapOf(conflict.conflicts.single().fact to MergeChoice.INCOMING))
        assertTrue(resolved.conflicts.isEmpty())
        local.applyImport(resolved)
        val profile = ready(local).ledger.subscriptions.getValue(subscription).profile
        assertEquals("备份名称", profile.name)
        assertEquals("续费套餐", profile.note)
        assertEquals(listOf(2, 1), profile.remindDays)
        directory.deleteRecursively()
        Unit
    }

    private fun ready(repository: LedgerRepository) = repository.state.value as RepositoryState.Ready
    private fun event(payload: LedgerEventPayload) = LedgerEventCodec.encode(LedgerId(newId()), payload)
    private val day = LocalDate.of(2027, 1, 1)
}

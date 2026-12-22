package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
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

    @Test fun historicalRestoreReactivatesEntireMetadataChain() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val path = directory.resolve("ledger.jsonl")
        val writer = LedgerId(newId())
        val repository = LedgerRepository(path, writer)
        repository.open()
        val initial = requireNotNull(ready(repository).ledger.facts.head)
        val subscription = LedgerId(newId())
        repository.commit(requireNotNull(repository.preview("登记", day, listOf(event(SubscriptionCreate(subscription,
            SubscriptionProfile("初始名称", BusinessDate(day.toString()))))))))
        val created = ready(repository).ledger.subscriptions.getValue(subscription)
        val edited = repository.commit(requireNotNull(repository.preview("改名", day, listOf(event(SubscriptionEdit(subscription,
            created.profileVersion, created.profile.copy(name = "新名称")))))))
        repository.commit(requireNotNull(repository.previewRestore(initial, day)))
        assertTrue(ready(repository).ledger.subscriptions.isEmpty())
        repository.commit(requireNotNull(repository.previewRestore(edited, day)))
        val reopened = LedgerRepository(path, writer)
        reopened.open()
        assertEquals("新名称", ready(reopened).ledger.subscriptions.getValue(subscription).profile.name)
        directory.deleteRecursively()
        Unit
    }

    @Test fun categoryIdentitySurvivesRenamingAndRestoringItsMembership() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val repository = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
        repository.open()
        val category = LedgerId(newId())
        val empty = LedgerId(newId())
        val subscription = LedgerId(newId())
        val created = repository.commit(requireNotNull(repository.preview("建立分类", day, listOf(
            event(CategoryCreate(category, "学习")), event(CategoryCreate(empty, "空分类")),
            event(SubscriptionCreate(subscription, SubscriptionProfile("订阅", BusinessDate(day.toString()), category)))))))
        val prior = ready(repository).ledger.categories.getValue(category)
        repository.commit(requireNotNull(repository.preview("修改分类名称", day, listOf(event(CategoryRename(category, prior.version, "个人学习"))))))
        assertEquals(category, ready(repository).ledger.subscriptions.getValue(subscription).profile.category)
        assertEquals("个人学习", ready(repository).ledger.categories.getValue(category).name)
        val historical = repository.snapshotAt(created)
        val selected = LedgerRestoreSelection(ready(repository).ledger, historical).select(RecordRef(RecordKind.CATEGORY, category.value))
        repository.commit(requireNotNull(repository.previewRestore(created, day, selected)))
        assertEquals(setOf(category, empty), ready(repository).ledger.categories.keys)
        assertEquals("学习", ready(repository).ledger.categories.getValue(category).name)
        assertEquals(category, ready(repository).ledger.subscriptions.getValue(subscription).profile.category)
        directory.deleteRecursively()
        Unit
    }

    @Test fun selectiveRevertRetainsAFieldEditedAgainEvenWhenReturnedToTheSameValue() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val repository = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
        repository.open()
        val subscription = LedgerId(newId())
        repository.commit(requireNotNull(repository.preview("登记", day, listOf(event(SubscriptionCreate(subscription,
            SubscriptionProfile("影音", BusinessDate(day.toString()))))))))
        suspend fun edit(change: (SubscriptionProfile) -> SubscriptionProfile): LedgerId {
            val record = ready(repository).ledger.subscriptions.getValue(subscription)
            return repository.commit(requireNotNull(repository.preview("修改资料", day,
                listOf(event(SubscriptionEdit(subscription, record.profileVersion, change(record.profile)))))))
        }
        val target = edit { it.copy(name = "视频", remindDays = listOf(1)) }
        edit { it.copy(name = "其他名称", note = "后续备注") }
        edit { it.copy(name = "视频") }
        val reverted = requireNotNull(repository.previewRevert(target, day))
        assertTrue(reverted.preserved.any { it.contains("名称") })
        repository.commit(reverted)
        val profile = ready(repository).ledger.subscriptions.getValue(subscription).profile
        assertEquals("视频", profile.name)
        assertEquals("后续备注", profile.note)
        assertEquals(listOf(7, 3, 0), profile.remindDays)
        directory.deleteRecursively()
        Unit
    }

    @Test fun singlePaymentRestoreRestoresUpgradeChainAndKeepsIndependentPurchase() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val repository = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
        repository.open()
        val subscription = LedgerId(newId())
        val standard = LedgerId(newId())
        val next = LedgerId(newId())
        fun date(offset: Long) = BusinessDate(day.plusDays(offset).toString())
        fun known(value: String) = RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY"))
        fun purchase(plan: LedgerId, start: Long, end: Long, value: String): Pair<LedgerId, List<FactEvent>> {
            val entitlement = LedgerId(newId())
            val cash = event(LedgerEventPayload.CashPay(subscription = subscription, on = date(start), amount = known(value), source = CashSource.MANUAL))
            return entitlement to listOf(cash, LedgerEventCodec.encode(entitlement, LedgerEventPayload.EntitlementGrant(subscription, plan,
                EntitlementKind.FINITE, date(start), date(end))), event(LedgerEventPayload.AllocationAssign(LedgerId(cash.id),
                AllocationDestination(AllocationTargetKind.ENTITLEMENT, entitlement), AllocationAmount.Full)))
        }
        val (first, opening) = purchase(standard, 0, 30, "100")
        val initial = repository.commit(requireNotNull(repository.preview("首次购买", day, listOf(
            event(SubscriptionCreate(subscription, SubscriptionProfile("影音", date(0)))),
            event(LedgerEventPayload.PlanDefine(subscription, standard, "标准")), event(LedgerEventPayload.PlanDefine(subscription, next, "升级"))) + opening)))
        val (upgraded, upgradeEvents) = purchase(next, 10, 40, "150")
        val upgrade = repository.commit(requireNotNull(repository.preview("升级", day, upgradeEvents +
            event(LedgerEventPayload.EntitlementChange(listOf(first), upgraded, date(10), UpgradeCompensation.None)))))
        val (independent, independentEvents) = purchase(next, 50, 80, "200")
        repository.commit(requireNotNull(repository.preview("独立购买", day, independentEvents)))
        val past = repository.snapshotAt(initial)
        val firstSelection = LedgerRestoreSelection(ready(repository).ledger, past).select(RecordRef(RecordKind.PAYMENT, first.value))
        repository.commit(requireNotNull(repository.previewRestore(initial, day, firstSelection)))
        assertEquals(setOf(first, independent), ready(repository).ledger.entitlements.keys)
        val upgradedPast = repository.snapshotAt(upgrade)
        val upgradedSelection = LedgerRestoreSelection(ready(repository).ledger, upgradedPast).select(RecordRef(RecordKind.PAYMENT, upgraded.value))
        repository.commit(requireNotNull(repository.previewRestore(upgrade, day, upgradedSelection)))
        assertEquals(setOf(first, upgraded, independent), ready(repository).ledger.entitlements.keys)
        assertEquals(3, ready(repository).ledger.cash.size)
        directory.deleteRecursively()
        Unit
    }

    @Test fun selectiveRevertOffersChoicesForALaterUpgradeDependingOnTheReversedPurchase() = runBlocking {
        val directory = File("build/journal-repository-tests/${newId()}")
        val repository = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
        repository.open()
        val subscription = LedgerId(newId())
        val plan = LedgerId(newId())
        val next = LedgerId(newId())
        fun date(offset: Long) = BusinessDate(day.plusDays(offset).toString())
        fun purchase(targetPlan: LedgerId, start: Long, end: Long): Pair<LedgerId, List<FactEvent>> {
            val cash = event(LedgerEventPayload.CashPay(subscription = subscription, on = date(start),
                amount = RecordedAmount.Known(DecimalValue("100"), CurrencyCode("CNY")), source = CashSource.MANUAL))
            val entitlement = event(LedgerEventPayload.EntitlementGrant(subscription, targetPlan, EntitlementKind.FINITE, date(start), date(end)))
            val id = LedgerId(entitlement.id)
            return id to listOf(cash, entitlement, event(LedgerEventPayload.AllocationAssign(LedgerId(cash.id),
                AllocationDestination(AllocationTargetKind.ENTITLEMENT, id), AllocationAmount.Full)))
        }
        val (alternative, first) = purchase(plan, 0, 30)
        repository.commit(requireNotNull(repository.preview("首次购买", day, listOf(event(SubscriptionCreate(subscription,
            SubscriptionProfile("影音", date(0)))), event(LedgerEventPayload.PlanDefine(subscription, plan, "标准")),
            event(LedgerEventPayload.PlanDefine(subscription, next, "升级"))) + first)))
        val (source, sourceEvents) = purchase(plan, 0, 30)
        val reversed = repository.commit(requireNotNull(repository.preview("另一次购买", day, sourceEvents)), warningsConfirmed = true)
        val (target, targetEvents) = purchase(next, 10, 40)
        repository.commit(requireNotNull(repository.preview("随后升级", day, targetEvents + event(LedgerEventPayload.EntitlementChange(
            listOf(source), target, date(10), UpgradeCompensation.None)))), warningsConfirmed = true)
        val keep = requireNotNull(repository.previewRevert(reversed, day))
        assertEquals(listOf(alternative), keep.revertDependencies.single().sources)
        assertEquals(setOf(alternative, target), keep.result.entitlements.keys)
        assertTrue(keep.result.upgrades.isEmpty())
        val remove = requireNotNull(repository.previewRevert(reversed, day, mapOf(target to ReversalChoice.RemovePayment)))
        assertEquals(setOf(alternative), remove.result.entitlements.keys)
        val reassign = requireNotNull(repository.previewRevert(reversed, day, mapOf(target to ReversalChoice.UseSource(alternative))))
        assertEquals(target, reassign.result.upgrades.single().target)
        repository.commit(reassign, warningsConfirmed = true)
        assertEquals(setOf(alternative, target), ready(repository).ledger.entitlements.keys)
        assertEquals(2, ready(repository).ledger.cash.size)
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
        val remoteHead = requireNotNull(source.compiled.facts.head)
        val remoteProfile = source.compiled.subscriptions.getValue(subscription).profile
        local.commit(requireNotNull(local.previewRestore(remoteHead, day)))
        assertEquals(remoteProfile, ready(local).ledger.subscriptions.getValue(subscription).profile)
        local.open()
        assertEquals(remoteProfile, ready(local).ledger.subscriptions.getValue(subscription).profile)
        directory.deleteRecursively()
        Unit
    }

    private fun ready(repository: LedgerRepository) = repository.state.value as RepositoryState.Ready
    private fun event(payload: LedgerEventPayload) = LedgerEventCodec.encode(LedgerId(newId()), payload)
    private val day = LocalDate.of(2027, 1, 1)
}

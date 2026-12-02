package icu.gxb.subtrace.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.BookingTerms
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerStoreTest {
    @Test
    fun planChainRestoreIncludesDownstreamPurchasesAndLeavesOtherRecordsIntact() = runBlocking {
        store().use { store ->
            val service = Subscription("service", "服务", startDay = START)
            val first = Payment("lite", service.id, START, START, START + 366, Money("100", "CNY"), planName = "Lite")
            val standard = Payment("standard", service.id, START + 183, START + 183, START + 549, Money("150", "CNY"),
                planName = "Standard", upgrade = PlanUpgrade(first.id, "Lite", Money("50", "CNY")))
            val pro = Payment("pro", service.id, START + 300, START + 300, START + 665, null,
                planName = "Pro", upgrade = PlanUpgrade(standard.id, "Standard"))
            store.update("开通 Lite") { it.copy(subscriptions = mapOf(service.id to service), payments = mapOf(first.id to first)) }
            val opened = store.history.first().first().id
            val form = store.state.first().previewPlanChange(service.id, standard.id) {
                it.copy(payments = it.payments + (standard.id to standard))
            }
            store.update("升级至 Standard", form::applyTo)
            store.update("再次保存升级", form::applyTo)
            assertEquals(2, store.history.first().size)
            store.update("升级至 Pro") { it.copy(payments = it.payments + (pro.id to pro)) }
            val withPro = store.history.first().first().id
            val current = store.state.first()
            val removal = current.previewPlanChange(service.id, standard.id) { it.removePaymentWithUpgrades(standard.id) }
            assertTrue(removal.requiresReview)
            assertEquals(setOf(first.id, standard.id, pro.id), removal.affectedPaymentIds)
            assertEquals(setOf(first.id), removal.after.payments.keys)
            val receipt = requireNotNull(store.updateWithReceipt("删除升级", removal::applyTo))
            assertTrue(store.undoRevision(receipt))
            assertEquals(current, store.state.first())
            val edit = current.previewPlanChange(service.id, first.id) {
                it.copy(payments = it.payments + (first.id to first.copy(amount = Money("90", "CNY"))))
            }
            store.update("补充备注") { it.copy(payments = it.payments + (pro.id to pro.copy(note = "已确认"))) }
            expect<StalePreviewException> { store.update("提交旧预览", edit::applyTo) }
            val independent = payment("other", service.id).copy(startDay = START + 800, endDay = START + 831)
            store.update("单独购买") { it.copy(payments = it.payments + (independent.id to independent)) }
            val original = store.previewRestore(opened, RecordRef(RecordKind.PAYMENT, first.id))
            assertEquals(setOf(standard.id, pro.id), original.changes.map { it.record.id }.toSet())
            assertEquals(setOf(first.id, standard.id, pro.id), original.planEffects.map { it.paymentId }.toSet())
            store.restore(original)
            assertEquals(setOf(first.id, independent.id), store.state.first().payments.keys)
            store.restore(store.previewRestore(withPro, RecordRef(RecordKind.PAYMENT, pro.id)))
            val restored = store.state.first()
            assertEquals(current.payments + (independent.id to independent), restored.payments)
            val archive = store.parseBackup(store.exportBackup())
            assertEquals(5, archive.archive.format)
            assertEquals(restored, archive.records.toState())
            val forged = archive.archive.copy(format = 3, revisions = archive.archive.revisions.map { it.copy(version = 3) })
            expect<IllegalArgumentException> { store.parseBackup(ledgerJson.encodeToString(forged)) }
        }
    }

    @Test
    fun restoringDateOnlyUpgradeRestoresItsSourceDateAndPreservesOtherSettings() = runBlocking {
        store().use { store ->
            val service = Subscription("date", "Lite", startDay = START, mode = TrackingMode.DATE_ONLY, expiryDay = START + 90)
            val upgrade = Payment("upgrade", service.id, START + 30, START + 30, START + 395,
                planName = "Standard", upgrade = PlanUpgrade(null, "Lite"))
            store.update("登记到期日") { it.copy(subscriptions = mapOf(service.id to service)) }
            store.update("升级") { it.copy(payments = mapOf(upgrade.id to upgrade)) }
            val purchase = store.history.first().first().id
            store.update("移除升级并更正日期") { it.copy(
                subscriptions = mapOf(service.id to service.copy(name = "我的服务", expiryDay = START + 20)), payments = emptyMap()) }
            val preview = store.previewRestore(purchase, RecordRef(RecordKind.PAYMENT, upgrade.id))
            assertEquals(setOf(RecordKind.SUBSCRIPTION, RecordKind.PAYMENT), preview.changes.map { it.record.kind }.toSet())
            store.restore(preview)
            val result = store.state.first()
            assertEquals(service.copy(name = "我的服务"), result.subscriptions.getValue(service.id))
            assertEquals(upgrade, result.payments.getValue(upgrade.id))
            assertEquals(result, store.parseBackup(store.exportBackup()).records.toState())
        }
    }

    @Test
    fun versionTwoBackupPreservesPartialAllocationsAndAllowsCorrectingHistoricalRefunds() = runBlocking {
        val music = Subscription("music", "音乐", startDay = START, standardPrice = Money("15", "CNY"))
        val video = Subscription("video", "视频", startDay = START)
        val bundle = Bundle("pack", "联名权益", Money("148", "CNY"), START, START, START + 30)
        val oldPayment = payment("p", music.id).copy(amount = Money("68.0049", "CNY"), refund = Money("500", "CNY"))
        val versionTwo = store().use { source ->
            source.update("登记权益") { ledger ->
                val parts = listOf(music, video).map { BundlePart(it, START, START + 30) }
                val state = Billing.saveBundle(ledger, bundle, parts)
                state.copy(payments = state.payments + ("p" to payment("p", music.id)))
            }
            source.update("移除联合会员") { Billing.removeBundle(it, bundle.id) }
            val archive = source.parseBackup(source.exportBackup()).archive
            archive.copy(format = 2, revisions = archive.revisions.map { revision ->
                revision.copy(version = 2, changes = revision.changes.map oldChange@{ change ->
                    val fields = change.after ?: return@oldChange change
                    val oldFields = when {
                        change.record.kind == RecordKind.BUNDLE -> JsonObject(fields - "allocationRule")
                        change.record.kind == RecordKind.BUNDLE_RECEIPT ->
                            JsonObject(fields + ("bundle" to JsonObject(fields.getValue("bundle").jsonObject - "allocationRule")))
                        change.record == RecordRef(RecordKind.PAYMENT, "p") -> ledgerJson.encodeToJsonElement(oldPayment).jsonObject
                        else -> fields
                    }
                    change.copy(after = oldFields)
                })
            })
        }
        store().use { target ->
            val backup = target.parseBackup(ledgerJson.encodeToString(versionTwo))
            target.applyImport(target.previewImport(backup))
            val imported = target.state.first()
            assertEquals(AllocationRule.KNOWN_PRICES, imported.bundleReceipts.getValue("pack").bundle.allocationRule)
            assertEquals("148", imported.payments.values.single { it.subscriptionId == music.id && it.id != "p" }.amount?.amount)
            target.addSubscription("another", "其他")
            target.update("更正退款和实付精度") { state ->
                val corrected = oldPayment.copy(amount = Money("68", "CNY"), refund = Money("50", "CNY"))
                state.copy(payments = state.payments + (corrected.id to corrected))
            }
            val current = target.parseBackup(target.exportBackup())
            assertEquals(versionTwo.revisions, current.archive.revisions.take(2))
            assertEquals("50", current.records.toState().payments.getValue("p").refund?.amount)
            val last = current.archive.revisions.last()
            val paymentRef = RecordRef(RecordKind.PAYMENT, "p")
            val invalid = oldPayment.copy(amount = Money("1e3", "CNY"))
            val invalidChange = RecordedChange(paymentRef, ledgerJson.encodeToJsonElement(invalid).jsonObject)
            for (action in RevisionAction.entries) {
                val changed = last.copy(action = action, changes = listOf(invalidChange),
                    restoredFrom = versionTwo.headId.takeIf { action != RevisionAction.UPDATE })
                val archive = current.archive.copy(revisions = current.archive.revisions.dropLast(1) + changed)
                expect<IllegalArgumentException> { target.parseBackup(ledgerJson.encodeToString(archive)) }
            }
            val downgraded = current.archive.copy(revisions = current.archive.revisions.dropLast(1) + last.copy(version = 2))
            expect<IllegalArgumentException> { target.parseBackup(ledgerJson.encodeToString(downgraded)) }
            target.restore(target.previewRestore(versionTwo.revisions.first().id, null))
            val restored = target.parseBackup(target.exportBackup()).records.toState()
            assertEquals(AllocationRule.KNOWN_PRICES, restored.bundles.getValue("pack").allocationRule)
            assertEquals(oldPayment, restored.payments.getValue("p"))
        }
    }

    @Test
    fun undoAppendsRevertAndRejectsReceiptsAfterAnotherWrite() = runBlocking {
        store().use { store ->
            val seeded = Subscription("music", "音乐", startDay = START)
            val first = requireNotNull(store.updateWithReceipt("新建订阅") {
                it.copy(subscriptions = mapOf(seeded.id to seeded))
            })
            val before = store.snapshot.first()
            val removed = requireNotNull(store.updateWithReceipt("删除订阅") {
                it.copy(subscriptions = it.subscriptions - seeded.id)
            })
            assertFalse(store.undoRevision(first))
            assertTrue(store.undoRevision(removed))
            val restored = store.snapshot.first()
            assertEquals(before.state, restored.state)
            assertEquals(RevisionAction.REVERT, restored.newestRevision?.action)
            assertEquals(removed.appliedHead, restored.newestRevision?.restoredFrom)
            assertEquals(listOf(removed.appliedHead, first.appliedHead), restored.history.drop(1).map(Revision::id))

            val stale = requireNotNull(store.updateWithReceipt("删除订阅") {
                it.copy(subscriptions = it.subscriptions - seeded.id)
            })
            store.addSubscription("video", "视频")
            val afterAnotherWrite = store.snapshot.first()
            assertFalse(store.undoRevision(stale))
            assertEquals(afterAnotherWrite, store.snapshot.first())
        }
    }

    @Test
    fun concurrentWritesAndValidationUseOneJournal() = runBlocking {
        store().use { store ->
            coroutineScope {
                launch { store.addSubscription("music", "音乐") }
                launch { store.addSubscription("video", "视频") }
            }
            val afterWrites = store.snapshot.first()
            assertEquals(setOf("music", "video"), afterWrites.state.subscriptions.keys)
            assertEquals(listOf(2L, 1L), afterWrites.history.map(Revision::sequence))
            assertEquals(listOf(afterWrites.history.last().id), afterWrites.newestRevision?.parents)
            expect<IllegalArgumentException> {
                store.update("添加付费") { it.copy(payments = mapOf("orphan" to payment("orphan", "missing"))) }
            }
            assertEquals(afterWrites, store.snapshot.first())
            store.addSubscription("storage", "存储")
            assertEquals(listOf(3L, 2L, 1L), store.history.first().map(Revision::sequence))
        }
    }

    @Test
    fun subscriptionRestoreKeepsCurrentPaymentsAndRecoversCoDeletedPayments() = runBlocking {
        store().use { store ->
            store.addSubscription("music", "音乐")
            val original = store.history.first().first()
            store.update("添加付费") {
                it.copy(payments = mapOf("first" to payment("first", "music"), "second" to payment("second", "music")))
            }
            store.update("编辑订阅") { state ->
                val renamed = state.subscriptions.getValue("music").copy(name = "会员", cycleCount = 3)
                state.copy(subscriptions = mapOf(renamed.id to renamed))
            }
            val ref = RecordRef(RecordKind.SUBSCRIPTION, "music")
            val stale = store.previewRestore(original.id, ref)
            store.update("删除第一笔付费") { it.copy(payments = it.payments - "first") }
            expect<StalePreviewException> { store.restore(stale) }

            store.restore(store.previewRestore(original.id, ref))
            val settings = store.snapshot.first()
            assertEquals("音乐", settings.state.subscriptions.getValue("music").name)
            assertEquals(1, settings.state.subscriptions.getValue("music").cycleCount)
            assertEquals(setOf("second"), settings.state.payments.keys)
            assertEquals(original.id, settings.newestRevision?.restoredFrom)

            store.update("删除订阅") { it.copy(subscriptions = emptyMap(), payments = emptyMap()) }
            val preview = store.previewRestore(original.id, ref)
            assertEquals(2, preview.added)
            store.restore(preview)
            val restored = store.snapshot.first()
            assertEquals("音乐", restored.state.subscriptions.getValue("music").name)
            assertEquals(setOf("second"), restored.state.payments.keys)
            assertEquals("删除订阅", restored.history[1].description)
        }
    }

    @Test
    fun recoveringEitherSubscriptionDeletionRestoresItsOwnPayments() = runBlocking {
        store().use { store ->
            val subscription = Subscription(newId(), "音乐", startDay = START)
            val first = payment(newId(), subscription.id)
            val second = payment(newId(), subscription.id)
            val ref = RecordRef(RecordKind.SUBSCRIPTION, subscription.id)
            store.update("登记订阅和首笔付款") {
                it.copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(first.id to first))
            }
            store.update("第一次删除订阅") { it.copy(subscriptions = emptyMap(), payments = emptyMap()) }
            val firstDeletion = store.history.first().first()
            store.restore(store.previewRestore(firstDeletion.id, ref))
            store.update("替换付款记录") { it.copy(payments = mapOf(second.id to second)) }
            store.update("第二次删除订阅") { it.copy(subscriptions = emptyMap(), payments = emptyMap()) }
            val secondDeletion = store.history.first().first()
            val recent = store.previewRestore(secondDeletion.id, ref)
            assertEquals(secondDeletion.parents.single(), recent.revision.id)
            assertEquals(setOf(ref, RecordRef(RecordKind.PAYMENT, second.id)), recent.changes.map { it.record }.toSet())
            val earlier = store.previewRestore(firstDeletion.id, ref)
            assertEquals(firstDeletion.parents.single(), earlier.revision.id)
            store.restore(earlier)
            assertEquals(mapOf(first.id to first), store.state.first().payments)
            assertEquals(earlier.revision.id, store.history.first().first().restoredFrom)
        }
    }

    @Test
    fun bundleHistoryStoresPurchaseFactsAndRecomputesSharesWhenTheSubscriptionGetsAPrice() = runBlocking {
        store().use { store ->
            val purchase = Bundle("joint", "双会员", Money("100", "CNY", BookingTerms("CNY")), START, START, START + 30)
            val fixed = Subscription("fixed", "固定分摊", startDay = START)
            val pending = Subscription("pending", "待定分摊", startDay = START)
            store.update("购买双会员") { ledger ->
                Billing.saveBundle(ledger, purchase, listOf(
                    BundlePart(fixed, START, START + 30, fixed = ledger.money("5", "USD", "30")),
                    BundlePart(pending, START, START + 10),
                ))
            }
            val original = store.parseBackup(store.exportBackup())
            val payments = original.records.filterKeys { it.kind == RecordKind.PAYMENT }
            assertEquals(2, payments.size)
            assertTrue(payments.values.all { "amount" !in it && it.getValue("source").jsonPrimitive.content == "BUNDLE" })
            val fixedInput = requireNotNull(original.records.toState().payments.values.single { it.subscriptionId == fixed.id }.bundleFixed)
            assertEquals("USD", fixedInput.currency)
            assertEquals("5", fixedInput.amount)
            assertEquals("30", fixedInput.terms.settled)
            assertEquals(0, Billing.unallocated(purchase, original.records.toState().payments.values).compareTo(70.toBigDecimal()))
            store.update("补录子订阅标准价") { ledger ->
                ledger.copy(subscriptions = ledger.subscriptions +
                    (pending.id to pending.copy(standardPrice = ledger.money("40", "CNY", null))))
            }
            val priced = store.parseBackup(store.exportBackup())
            assertEquals(setOf(RecordKind.SUBSCRIPTION), priced.archive.revisions.last().changes.map { it.record.kind }.toSet())
            val assigned = priced.records.toState().payments.values.single { it.subscriptionId == pending.id }
            assertEquals("70", assigned.amount?.base)
            store.update("移除联合会员") { Billing.removeBundle(it, purchase.id) }
            val detached = store.parseBackup(store.exportBackup())
            val receipt = requireNotNull(detached.records[RecordRef(RecordKind.BUNDLE_RECEIPT, purchase.id)])
            assertTrue("members" in receipt)
            assertFalse("unallocated" in receipt || "allocations" in receipt)
            assertTrue(detached.records.filterKeys { it.kind == RecordKind.PAYMENT }.values.all { "amount" !in it })
            this@LedgerStoreTest.store().use { copy ->
                copy.applyImport(copy.previewImport(copy.parseBackup(store.exportBackup())))
                assertEquals(detached.records.toState(), copy.state.first())
                copy.restore(copy.previewRestore(requireNotNull(priced.headId), RecordRef(RecordKind.BUNDLE, purchase.id)))
                assertEquals(priced.records.toState(), copy.state.first())
            }
        }
    }

    @Test
    fun bundleRestoreRelinksTheRecordedSplitsAndKeepsRateEdits() = runBlocking {
        store().use { store ->
            store.addSubscription("music", "音乐")
            store.addSubscription("video", "视频")
            val bundle = Bundle("bundle", "联合会员", Money("20", "CNY", BookingTerms("CNY")), START, START, START + 31)
            store.update("创建联合会员") { ledger ->
                val parts = ledger.subscriptions.values.map { BundlePart(it, START, START + 31, weight = ledger.money("1", "CNY", null)) }
                Billing.saveBundle(ledger, bundle, parts)
            }
            val created = store.snapshot.first()
            val payment = created.state.payments.values.first()
            val createdRevision = requireNotNull(created.newestRevision).id
            expect<IllegalArgumentException> {
                store.previewRestore(createdRevision, RecordRef(RecordKind.PAYMENT, payment.id))
            }
            val group = RecordRef(RecordKind.BUNDLE, bundle.id)
            store.update("登记成员退款") { state ->
                val refunded = payment.copy(refund = state.money("2", "CNY", null))
                state.copy(payments = state.payments + (payment.id to refunded))
            }
            val beforeDeletion = store.snapshot.first()
            assertEquals(listOf(RecordRef(RecordKind.PAYMENT, payment.id)),
                beforeDeletion.history.first().changesFor(group).map { it.record })
            store.update("删除联合会员") { Billing.removeBundle(it, bundle.id) }
            val deletion = requireNotNull(store.snapshot.first().newestRevision).id
            store.update("保存汇率") { it.copy(rates = mapOf("USD" to Rate("USD", "7.2"))) }
            assertTrue(store.state.first().payments.values.all { it.bundleId == null })

            val scoped = store.previewRestore(deletion, group)
            assertEquals(beforeDeletion.newestRevision?.id, scoped.revision.id)
            assertEquals(1, scoped.added)
            assertEquals(2, scoped.updated)
            store.restore(scoped)
            val recovered = store.state.first()
            assertEquals(created.state.bundles, recovered.bundles)
            assertEquals(beforeDeletion.state.payments, recovered.payments)
            assertEquals(mapOf("USD" to Rate("USD", "7.2")), recovered.rates)
            assertTrue(recovered.bundleReceipts.isEmpty())

            val receipt = RecordRef(RecordKind.BUNDLE_RECEIPT, bundle.id)
            store.restore(store.previewRestore(deletion, receipt))
            store.update("登记分摊退款") { ledger ->
                val detached = ledger.payments.getValue(payment.id).copy(refund = ledger.money("3", "CNY", null))
                ledger.copy(payments = ledger.payments + (detached.id to detached))
            }
            store.update("删除子订阅及其付费") { ledger ->
                ledger.copy(subscriptions = ledger.subscriptions - payment.subscriptionId,
                    payments = ledger.payments - payment.id)
            }
            val afterRemoval = store.state.first()
            assertEquals("3", afterRemoval.bundleReceipts.getValue(bundle.id).members.getValue(payment.id).refundedBase)
            val report = Reports.calculate(afterRemoval, START, START + 31)
            assertEquals(0, report.totalPaid.compareTo(17.toBigDecimal()))
            assertEquals(1, report.payments.size)
            expect<IllegalArgumentException> { store.previewRestore(createdRevision, RecordRef(RecordKind.BUNDLE, bundle.id)) }
            store().use { imported ->
                imported.applyImport(imported.previewImport(imported.parseBackup(store.exportBackup())))
                assertEquals(afterRemoval, imported.state.first())
            }
        }
    }

    @Test
    fun backupRestoresTimelineAndProtectsDifferentHistories() = runBlocking {
        store().use { first ->
            first.addSubscription("music", "音乐")
            val old = first.exportBackup()
            first.addSubscription("video", "视频")
            val latest = first.exportBackup()

            store().use { second ->
                val fresh = second.previewImport(second.parseBackup(old))
                assertEquals(ImportKind.FRESH, fresh.kind)
                second.applyImport(fresh)
                val newer = second.previewImport(second.parseBackup(latest))
                assertEquals(ImportKind.NEWER, newer.kind)
                second.applyImport(newer)
                assertEquals(first.snapshot.first(), second.snapshot.first())
                assertEquals(ImportKind.CURRENT, second.previewImport(second.parseBackup(latest)).kind)

                val older = second.previewImport(second.parseBackup(old))
                assertEquals(ImportKind.OLDER, older.kind)
                assertFalse(older.requiresSafetyBackup)
                second.applyImport(older)
                val afterOlder = second.snapshot.first()
                assertEquals(setOf("music"), afterOlder.state.subscriptions.keys)
                assertEquals(3, afterOlder.history.size)
                assertEquals(RevisionAction.RESTORE_BACKUP, afterOlder.newestRevision?.action)
                assertNotEquals(first.history.first().first().actorId, afterOlder.newestRevision?.actorId)
                assertEquals(1L, afterOlder.newestRevision?.sequence)
                assertEquals(3, second.parseBackup(second.exportBackup()).revisionCount)

                val divergent = first.previewImport(first.parseBackup(second.exportBackup()))
                assertEquals(ImportKind.NEWER, divergent.kind)
                first.addSubscription("book", "电子书")
                expect<StalePreviewException> { first.applyImport(divergent) }
                val incoming = first.previewImport(first.parseBackup(second.exportBackup()))
                assertEquals(ImportKind.DIFFERENT, incoming.kind)
                expect<IllegalStateException> { first.applyImport(incoming, safetyBackupSaved = true) }
                val safety = first.exportSafetyBackup(incoming)
                expect<IllegalStateException> { first.applyImport(incoming) }
                assertEquals(3, first.parseBackup(safety).revisionCount)
                first.applyImport(incoming, safetyBackupSaved = true)
                assertEquals(second.snapshot.first(), first.snapshot.first())
                first.addSubscription("game", "游戏")
                val newHead = first.history.first().first()
                assertNotEquals(afterOlder.history.last().actorId, newHead.actorId)
                assertEquals(1L, newHead.sequence)
            }
            val prior = first.snapshot.first()
            val serialized = ledgerJson.decodeFromString<BackupArchive>(latest)
            expect<IllegalArgumentException> { first.parseBackup(ledgerJson.encodeToString(serialized.copy(format = BACKUP_FORMAT + 1))) }
            assertEquals(prior, first.snapshot.first())
        }
    }

    @Test
    fun independentDatabaseFilesReplayTheSameBackupAndCreateSiblingRevisions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = store().use { source ->
            source.addSubscription(newId(), "共同订阅")
            source.exportBackup()
        }
        val names = List(2) { "ledger-${newId()}.db" }
        val writers = List(2) { newId() }
        try {
            val branches = names.mapIndexed { index, name ->
                fun open() = Room.databaseBuilder(context, LedgerDatabase::class.java, name).build()
                val recorded = LedgerStore(open(), writers[index]).use { branch ->
                    val backup = branch.parseBackup(original)
                    branch.applyImport(branch.previewImport(backup))
                    branch.addSubscription(newId(), "设备 ${index + 1}")
                    branch.snapshot.first()
                }
                val reopened = open()
                LedgerStore(reopened, writers[index]).use { branch ->
                    assertEquals(recorded, branch.snapshot.first())
                    val tables = reopened.openHelper.readableDatabase.query(
                        "SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'ledger_%'"
                    ).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }
                    assertEquals(setOf("ledger_metadata", "ledger_revisions", "ledger_snapshot_objects"), tables)
                }
                recorded
            }
            val first = branches[0].history.first()
            val second = branches[1].history.first()
            assertEquals(branches[0].history.last().id, first.parents.single())
            assertEquals(first.parents, second.parents)
            assertNotEquals(first.id, second.id)
            assertNotEquals(first.actorId, second.actorId)
            assertEquals(1L, first.sequence)
            assertEquals(1L, second.sequence)
        } finally {
            names.forEach(context::deleteDatabase)
        }
    }

    @Test
    fun importRejectsAnInvalidHeadAndConflictingRevisionIdentities() = runBlocking {
        store().use { store ->
            store.addSubscription("music", "音乐")
            val snapshot = store.snapshot.first()
            val archive = ledgerJson.decodeFromString<BackupArchive>(store.exportBackup())
            val revision = archive.revisions.single()
            expect<IllegalArgumentException> {
                store.parseBackup(ledgerJson.encodeToString(archive.copy(headId = null)))
            }
            expect<IllegalArgumentException> {
                store.parseBackup(ledgerJson.encodeToString(archive.copy(revisions =
                    listOf(revision.copy(version = REVISION_FORMAT + 1)))))
            }

            val differentContents = archive.copy(
                datasetId = newId(),
                revisions = listOf(revision.copy(description = "修改了同一版本的内容")),
            )
            expect<IllegalArgumentException> {
                store.previewImport(store.parseBackup(ledgerJson.encodeToString(differentContents)))
            }

            val differentId = newId()
            val differentSequence = archive.copy(headId = differentId, revisions = listOf(revision.copy(id = differentId)))
            expect<IllegalArgumentException> {
                store.previewImport(store.parseBackup(ledgerJson.encodeToString(differentSequence)))
            }
            assertEquals(snapshot, store.snapshot.first())
        }
    }

    private fun store(): LedgerStore {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return LedgerStore(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build(), newId())
    }

    private suspend fun LedgerStore.addSubscription(id: String, name: String) {
        update("添加订阅") { it.copy(subscriptions = it.subscriptions + (id to Subscription(id, name, startDay = START))) }
    }

    private inline fun <reified T : Throwable> expect(operation: () -> Unit) {
        try {
            operation()
        } catch (error: Throwable) {
            if (error is T) return
            throw error
        }
        fail("应当抛出 ${T::class.simpleName}")
    }

    private fun payment(id: String, subscriptionId: String) = Payment(
        id, subscriptionId, START, START, START + 31, Money("12", "CNY"),
    )

    companion object {
        private const val START = 20_700L
    }
}

package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.data.removePaymentWithUpgrades
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.DirectoryPreferences
import icu.gxb.subtrace.domain.LedgerTheme
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.domain.ReportPreferences
import icu.gxb.subtrace.domain.ReminderPolicy
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.includedInReports
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.UpgradeCompensationMethod
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.domainFieldTemplate
import icu.gxb.subtrace.domain.saveFieldTemplate
import icu.gxb.subtrace.domain.savePayment
import icu.gxb.subtrace.domain.switchBase
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.businessToday
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScreenEventPlannerTest {
    @get:Rule val folder = TemporaryFolder(File("build/screen-event-planner-tests").apply { mkdirs() })

    @Test fun builtInTemplateDefinitionsAndTheirEditsSurviveReplay() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("builtin-template.jsonl"), LedgerId(newId()))
        repository.open()
        val before = state(repository)
        val template = domainFieldTemplate
        val subscription = Subscription(newId(), "域名", startDay = day, templateId = template.id,
            fieldValues = mapOf(template.id to mapOf("registrar" to "示例注册商")))
        commit(repository, before.copy(subscriptions = mapOf(subscription.id to subscription), fieldTemplates = mapOf(template.id to template)))
        val initialHead = requireNotNull(ready(repository).facts.head)
        assertEquals(template, state(repository).fieldTemplates.getValue(template.id))
        val edited = template.copy(name = "域名服务", fields = template.fields.map { if (it.id == "registrar") it.copy(name = "服务商") else it })
        commit(repository, state(repository).saveFieldTemplate(edited, template))
        assertEquals(edited, state(repository).fieldTemplates.getValue(template.id))
        val backup = repository.exportBackup(folder.root.resolve("builtin-template-export.jsonl"))
        assertEquals(edited, ScreenLedgerProjection(backup.compiled, day).state().fieldTemplates.getValue(template.id))
        val restore = requireNotNull(repository.previewRestore(initialHead, LocalDate.ofEpochDay(day)))
        repository.commit(restore, credentialsConfirmed = true, warningsConfirmed = true)
        assertEquals(template, state(repository).fieldTemplates.getValue(template.id))
        assertEquals(subscription.fieldValues, state(repository).subscriptions.getValue(subscription.id).fieldValues)
    }

    @Test fun archivedCreationAndExistingSubscriptionArchivePreserveTheirReportChoice() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("archive-report-choice.jsonl"), LedgerId(newId()))
        repository.open()
        val archived = Subscription(newId(), "已归档", startDay = day, status = SubscriptionStatus.ARCHIVED)
        val active = Subscription(newId(), "使用中", startDay = day)
        commit(repository, state(repository).copy(subscriptions = listOf(archived, active).associateBy { it.id }))
        commit(repository, state(repository).let { current ->
            current.copy(subscriptions = current.subscriptions + (active.id to current.subscriptions.getValue(active.id).copy(status = SubscriptionStatus.ARCHIVED)))
        })
        val result = state(repository).subscriptions
        assertEquals(false, result.getValue(archived.id).includedInReports)
        assertEquals(true, result.getValue(active.id).includedInReports)
    }

    @Test fun presentationPreferencesMergeIntoTheLedgerAndRoundTripThroughHistory() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("presentation-preferences.jsonl"), LedgerId(newId()))
        repository.open()
        assertEquals("SUBSCRIPTIONS", presentationPreferences(emptyMap()).defaultPage)
        assertEquals("RECENT", state(repository).presentation.defaultPage)
        assertEquals(SettingValue.TextValue("RECENT"), ready(repository).settings["navigation.home"])
        val initialHead = requireNotNull(ready(repository).facts.head)
        val preferences = PresentationPreferences(LedgerTheme.DARK, false,
            DirectoryPreferences(true, "DUE", "", "EXPIRY", false), "REPORTS",
            ReportPreferences("CUSTOM", true, day - 10, day + 5))
        commit(repository, state(repository).copy(presentation = preferences))
        val exported = repository.exportBackup(folder.root.resolve("presentation-preferences-export.jsonl"))
        assertEquals(preferences, ScreenLedgerProjection(exported.compiled, day).state().presentation)
        assertEquals(preferences, presentationPreferences(ready(repository).settings))
        val restore = requireNotNull(repository.previewRestore(initialHead, LocalDate.ofEpochDay(day)))
        repository.commit(restore, credentialsConfirmed = true, warningsConfirmed = true)
        assertEquals(PresentationPreferences(), state(repository).presentation)
    }

    @Test fun businessTimezoneChangesPreserveRecordedDatesAndRestoreWithTheLedger() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("business-zone.jsonl"), LedgerId(newId()))
        repository.open()
        val subscription = Subscription(newId(), "时区测试", startDay = day, mode = TrackingMode.MANUAL)
        commit(repository, state(repository).copy(subscriptions = mapOf(subscription.id to subscription)))
        val before = requireNotNull(ready(repository).facts.head)
        val clock = Clock.fixed(Instant.parse("2026-12-22T02:00:00Z"), ZoneOffset.UTC)
        val original = state(repository).businessToday(clock)
        val zone = BusinessSettings("America/Los_Angeles")
        commit(repository, state(repository).copy(businessSettings = zone))
        val exported = repository.exportBackup(folder.root.resolve("business-zone-export.jsonl"))
        val restored = ScreenLedgerProjection(exported.compiled, day).state()
        assertEquals(zone, restored.businessSettings)
        assertEquals(original - 1, restored.businessToday(clock))
        assertEquals(day, restored.subscriptions.getValue(subscription.id).startDay)
        val restore = requireNotNull(repository.previewRestore(before, LocalDate.ofEpochDay(day)))
        repository.commit(restore, credentialsConfirmed = true, warningsConfirmed = true)
        assertEquals(BusinessSettings(), state(repository).businessSettings)
        assertEquals(day, state(repository).subscriptions.getValue(subscription.id).startDay)
    }

    @Test fun reminderPreferencesAreReplayedExportedAndRestored() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("reminder-policy.jsonl"), LedgerId(newId()))
        repository.open()
        val initialHead = requireNotNull(ready(repository).facts.head)
        val policy = ReminderPolicy(secondsOfDay = 22 * 3600 + 15 * 60, afterExpiry = true)
        commit(repository, state(repository).copy(reminderPolicy = policy))
        val exported = repository.exportBackup(folder.root.resolve("reminder-policy-export.jsonl"))
        assertEquals(policy, ScreenLedgerProjection(exported.compiled, day).state().reminderPolicy)
        assertEquals(policy, reminderPolicy(ready(repository).settings))
        val restore = requireNotNull(repository.previewRestore(initialHead, LocalDate.ofEpochDay(day)))
        repository.commit(restore, credentialsConfirmed = true, warningsConfirmed = true)
        assertEquals(ReminderPolicy(), state(repository).reminderPolicy)
    }

    @Test fun backupPreferencesAreReplayedAndExportedWithoutDeviceAuthorization() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("backup-policy.jsonl"), LedgerId(newId()))
        repository.open()
        val initialHead = requireNotNull(ready(repository).facts.head)
        val policy = BackupPolicy(enabled = true, intervalDays = 7, retention = 3, encrypted = true)
        commit(repository, state(repository).copy(backupPolicy = policy))
        val exported = repository.exportBackup(folder.root.resolve("backup-policy-export.jsonl"))
        val imported = ScreenLedgerProjection(exported.compiled, day).state()
        assertEquals(policy, imported.backupPolicy)
        assertEquals(policy, backupPolicy(ready(repository).settings))
        val restore = requireNotNull(repository.previewRestore(initialHead, LocalDate.ofEpochDay(day)))
        repository.commit(restore, credentialsConfirmed = true, warningsConfirmed = true)
        assertEquals(BackupPolicy(), state(repository).backupPolicy)
    }

    @Test fun effectiveStandardPriceChangesRetainEarlierPricesAndFrozenBundleShares() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("price-history.jsonl"), LedgerId(newId()))
        repository.open()
        val first = Subscription(newId(), "影音", startDay = day, mode = TrackingMode.CYCLE, standardPrice = Money("10", "CNY"))
        val second = first.copy(id = newId(), name = "音乐", standardPrice = Money("20", "CNY"))
        val purchase = Bundle(newId(), "组合", Money("30", "CNY"), day, day, day + 31)
        commit(repository, Billing.saveBundle(state(repository), purchase, listOf(first, second).map { BundlePart(it, day, day + 31) }))
        val plan = ready(repository).plans.values.single { it.subscription.value == first.id }.id
        val term = BillingPeriod(PeriodUnit.MONTH, 1)
        val originalShares = ready(repository).allocations.associate { it.destination.reference to it.amount }
        val originalPrice = ready(repository).facts.effectivePlanPrices().single { it.price.plan == plan }.fact.id
        suspend fun price(at: Long, original: RecordedAmount, booking: Money? = null, period: BillingPeriod = term) {
            val current = ready(repository)
            val date = LocalDate.ofEpochDay(day)
            val events = ScreenEventPlanner(current, date, OffsetDateTime.now()).planPriceChange(plan, at, period, original, booking)
            val preview = requireNotNull(repository.preview("登记标准价", date, events, current.facts.head))
            repository.commit(preview, credentialsConfirmed = true, warningsConfirmed = true)
        }
        fun known(value: String, currency: String = "CNY") = RecordedAmount.Known(DecimalValue(value), CurrencyCode(currency))
        price(day + 10, known("20"), Money("20", "CNY"))
        price(day + 10, known("25"), Money("25", "CNY"))
        val updated = ready(repository)
        val queries = LedgerQueries(updated)
        assertEquals(originalPrice, updated.facts.effectivePlanPrices().first { it.price.plan == plan }.fact.id)
        assertEquals(known("10"), queries.suggestPrice(plan, term, day)?.amount)
        assertEquals(known("25"), queries.suggestPrice(plan, term, day + 10)?.amount)
        assertEquals(listOf(Triple(day + 10, known("10"), known("25"))), queries.priceIncreases().map { Triple(it.day, it.previous, it.current) })
        assertEquals("25", ScreenLedgerProjection(updated, day + 10).state().subscriptions.getValue(first.id).standardPrice?.amount)
        assertEquals(originalShares, updated.allocations.associate { it.destination.reference to it.amount })
        price(day + 20, known("30", "USD"))
        val conversions = listOf("7", "7.2").map { rate ->
            val priced = state(repository).copy(rates = mapOf("USD" to Rate("USD", rate, false)))
            priced.money("30", "USD", null)
        }
        assertEquals(listOf("210", "216"), conversions.map { it.base })
        conversions.forEachIndexed { index, value -> price(day + 21 + index, known("30", "USD"), value) }
        price(day + 30, known("35"), Money("35", "CNY"))
        price(day + 40, RecordedAmount.UserUnknown)
        price(day + 50, known("40"), Money("40", "CNY"))
        price(day + 60, known("500"), Money("500", "CNY"), BillingPeriod(PeriodUnit.YEAR, 1))
        val final = LedgerQueries(ready(repository))
        assertEquals(known("30", "USD"), final.suggestPrice(plan, term, day + 20)?.amount)
        assertEquals(null, final.suggestPrice(plan, term, day + 40))
        assertEquals(known("40"), final.suggestPrice(plan, term, day + 60)?.amount)
        assertEquals(listOf(Triple(day + 10, known("10"), known("25"))), final.priceIncreases().map { Triple(it.day, it.previous, it.current) })
        assertEquals(originalShares, ready(repository).allocations.associate { it.destination.reference to it.amount })
    }

    @Test fun serviceNotesSurviveCorrectionRestoreAndAddingOrRemovingCash() = runBlocking {
        val path = folder.root.resolve("service-notes.jsonl")
        val repository = LedgerRepository(path, LedgerId(newId()))
        repository.open()
        val sub = Subscription(newId(), "赠送时长", startDay = day, mode = TrackingMode.MANUAL)
        val service = Payment(newId(), sub.id, null, day, day + 31, note = "BonusMonth")
        commit(repository, state(repository).copy(subscriptions = mapOf(sub.id to sub), payments = mapOf(service.id to service)))
        val head = requireNotNull(ready(repository).facts.head)
        repository.open()
        assertEquals(service.note, state(repository).payments.getValue(service.id).note)
        val corrected = service.copy(note = "赠送一个月\n兑换成功")
        commit(repository, state(repository).copy(payments = mapOf(service.id to corrected)))
        val backup = repository.exportBackup(folder.root.resolve("notes-export.jsonl"))
        assertEquals(corrected.note, ScreenLedgerProjection(backup.compiled, day).state().payments.getValue(service.id).note)
        assertTrue(backup.compiled.cash.isEmpty())
        val paid = service.copy(paidDay = day, amount = Money("8", "CNY"), note = "已付款")
        commit(repository, state(repository).copy(payments = mapOf(service.id to paid)))
        assertEquals(paid.note, state(repository).payments.getValue(service.id).note)
        assertEquals(1, ready(repository).cash.size)
        commit(repository, state(repository).copy(payments = mapOf(service.id to service.copy(note = ""))))
        assertEquals("", state(repository).payments.getValue(service.id).note)
        assertTrue(ready(repository).cash.isEmpty())
        val restore = requireNotNull(repository.previewRestore(head, LocalDate.ofEpochDay(day)))
        repository.commit(restore, credentialsConfirmed = true, warningsConfirmed = true)
        assertEquals(service.note, state(repository).payments.getValue(service.id).note)
    }

    @Test fun editingExistingScreenRecordsProducesTypedFactsAndReopensWithoutRoom() = runBlocking {
        val path = folder.root.resolve("ledger.jsonl")
        val writer = LedgerId(newId())
        val repository = LedgerRepository(path, writer)
        repository.open()
        val sub = Subscription(newId(), "影音", startDay = day, mode = TrackingMode.MANUAL)
        val payment = Payment(newId(), sub.id, day, day, day + 10, Money("100", "CNY"))
        val initial = state(repository).copy(subscriptions = mapOf(sub.id to sub), payments = mapOf(payment.id to payment))
        commit(repository, initial)
        val reopened = LedgerRepository(path, writer)
        reopened.open()
        assertEquals(sub.name, state(reopened).subscriptions.getValue(sub.id).name)
        assertEquals(payment, state(reopened).payments.getValue(payment.id))
        val changed = state(reopened).copy(payments = mapOf(payment.id to payment.copy(refund = Money("20", "CNY"), refundDay = day + 5)))
        commit(reopened, changed)
        val result = ready(reopened)
        assertEquals(1, result.cash.size)
        assertEquals(1, result.refunds.size)
        assertEquals(payment.copy(refund = Money("20", "CNY"), refundDay = day + 5), state(reopened).payments.getValue(payment.id))
        val earlier = LedgerQueries(result).report(day, day + 5)
        assertEquals(0, earlier.amortized.known.compareTo("50".toBigDecimal()))
        assertTrue(path.readText().contains("cash.pay"))
        assertTrue(path.readText().contains("cash.refund"))
    }

    @Test fun bundleScreenCreatesOneCashSourceAndIndependentMemberEntitlements() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("bundle.jsonl"), LedgerId(newId()))
        repository.open()
        val first = Subscription(newId(), "影音", startDay = day, mode = TrackingMode.MANUAL, standardPrice = Money("20", "CNY"))
        val second = Subscription(newId(), "音乐", startDay = day, mode = TrackingMode.MANUAL, standardPrice = Money("30", "CNY"))
        val bundle = Bundle(newId(), "联合会员", Money("50", "CNY"), day, day, day + 30)
        val target = Billing.saveBundle(state(repository), bundle, listOf(BundlePart(first, day, day + 30), BundlePart(second, day, day + 30)))
        commit(repository, target)
        val compiled = ready(repository)
        assertEquals(1, compiled.cash.size)
        assertEquals(2, compiled.entitlements.size)
        assertEquals(2, state(repository).payments.size)
        assertEquals(bundle.id, state(repository).bundles.values.single().id)
    }

    @Test fun renewingSharedMembershipFreezesEveryPurchaseAndDissolutionRetainsBothReceipts() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("bundle-renewal.jsonl"), LedgerId(newId()))
        repository.open()
        val first = Subscription(newId(), "视频", startDay = day)
        val second = Subscription(newId(), "音乐", startDay = day)
        val third = Subscription(newId(), "阅读", startDay = day)
        val bundle = Bundle(newId(), "联合关系", Money("60", "CNY"), day, day, day + 30, allocationRule = AllocationRule.EQUAL)
        commit(repository, Billing.saveBundle(state(repository), bundle, listOf(first, second).map { BundlePart(it, day, day + 30) }))
        val old = ready(repository)
        val oldCash = old.cash.values.single().id
        val oldShares = old.allocations.associate { it.destination.reference to it.amount }
        val renewal = Bundle(newId(), bundle.name, Money("80", "CNY"), day, day + 30, day + 60,
            allocationRule = AllocationRule.EQUAL, relationshipId = bundle.id)
        commit(repository, Billing.saveBundle(state(repository), renewal, listOf(first, third).map { BundlePart(it, day + 30, day + 60) }))
        val compiled = ready(repository)
        val purchases = compiled.facts.activeFacts.mapNotNull { it.payload as? BundlePurchase }.toList()
        assertEquals(2, purchases.size)
        assertEquals(setOf(LedgerId(bundle.id)), purchases.map { it.bundle }.toSet())
        assertEquals(setOf(LedgerId(bundle.id), LedgerId(renewal.id)), purchases.map { it.purchase }.toSet())
        assertEquals(oldShares, compiled.allocations.filter { it.cash == oldCash }.associate { it.destination.reference to it.amount })
        val membership = compiled.facts.activeFacts.mapNotNull { it.payload as? BundleMember }.toList()
        assertTrue(membership.any { it.subscription.value == second.id && it.action == BundleMembershipAction.LEAVE })
        assertTrue(membership.any { it.subscription.value == third.id && it.action == BundleMembershipAction.JOIN })
        commit(repository, state(repository).let { it.copy(bundles = it.bundles + (bundle.id to it.bundles.getValue(bundle.id).copy(archived = true))) })
        assertTrue(state(repository).bundles.getValue(bundle.id).archived)
        commit(repository, Billing.removeBundle(state(repository), renewal.id))
        val dissolved = state(repository)
        assertTrue(dissolved.bundles.isEmpty())
        assertEquals(setOf(bundle.id, renewal.id), dissolved.bundleReceipts.keys)
        assertEquals(2, ready(repository).cash.size)
        assertEquals(4, ready(repository).entitlements.size)
    }

    @Test fun removingAllPurchaseRecordsVoidsItsCashMembersAndAllocationsTogether() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("remove-purchase.jsonl"), LedgerId(newId()))
        repository.open()
        val first = Subscription(newId(), "影音", category = "娱乐", startDay = day, mode = TrackingMode.MANUAL)
        val second = Subscription(newId(), "音乐", startDay = day, mode = TrackingMode.MANUAL)
        val bundle = Bundle(newId(), "联合会员", Money("60", "CNY"), day, day, day + 30)
        val bought = Billing.saveBundle(state(repository), bundle, listOf(first, second).map { BundlePart(it, day, day + 30, fixed = Money("30", "CNY")) })
        commit(repository, bought)
        val stored = state(repository)
        assertEquals("娱乐", stored.categories.getValue(requireNotNull(stored.subscriptions.getValue(first.id).categoryId)).name)
        val removed = stored.copy(subscriptions = emptyMap(), payments = emptyMap(), bundles = emptyMap())
        commit(repository, removed)
        assertTrue(ready(repository).cash.isEmpty())
        assertTrue(ready(repository).entitlements.isEmpty())
        assertTrue(ready(repository).allocations.isEmpty())
        assertTrue(state(repository).bundles.isEmpty())
    }

    @Test fun dissolvingAnUnequallyAllocatedBundlePreservesFrozenSharesAndUnassignedCash() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("dissolve-purchase.jsonl"), LedgerId(newId()))
        repository.open()
        val first = Subscription(newId(), "影音", startDay = day, mode = TrackingMode.MANUAL)
        val second = Subscription(newId(), "音乐", startDay = day, mode = TrackingMode.MANUAL)
        val bundle = Bundle(newId(), "联合会员", Money("100", "CNY"), day, day, day + 30)
        val bought = Billing.saveBundle(state(repository), bundle, listOf(BundlePart(first, day, day + 30, fixed = Money("40", "CNY")),
            BundlePart(second, day, day + 30, fixed = Money("20", "CNY"))))
        commit(repository, bought)
        val before = CompiledReports(ready(repository)).calculate(day, day + 30)
        commit(repository, Billing.removeBundle(state(repository), bundle.id))
        val after = CompiledReports(ready(repository)).calculate(day, day + 30)
        assertEquals(before, after)
        assertEquals(0, after.unallocated.compareTo("40".toBigDecimal()))
        val detached = state(repository)
        Billing.validate(detached)
        assertEquals(setOf("40", "20"), detached.bundleReceipts.getValue(bundle.id).members.values.map { it.fixed?.amount }.toSet())
        assertTrue(detached.payments.values.all { it.bundleId == null && it.bundleFixed == null })
    }

    @Test fun dayCompensationRoundTripsWithSeparateCashAndExtensionCosts() = runBlocking {
        val path = folder.root.resolve("day-compensation.jsonl")
        val writer = LedgerId(newId())
        val repository = LedgerRepository(path, writer)
        repository.open()
        val subscription = Subscription(newId(), "影音", startDay = day, mode = TrackingMode.MANUAL)
        val source = Payment(newId(), subscription.id, day, day, day + 60, Money("100", "CNY"), planName = "Lite")
        commit(repository, state(repository).copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(source.id to source)))
        val target = Payment(newId(), subscription.id, day, day, day + 425, Money("300", "CNY"), planName = "Standard",
            term = ServiceTerm(CycleUnit.YEAR), upgrade = PlanUpgrade(source.id, "Lite", compensationMethod = UpgradeCompensationMethod.DAYS,
                compensatedDays = 60, referencePrice = Money("300", "CNY"), resetRenewalAnchor = true))
        commit(repository, state(repository).savePayment(target, null))
        val reopened = LedgerRepository(path, writer)
        reopened.open()
        assertEquals(target, state(reopened).payments.getValue(target.id))
        val compiled = ready(reopened)
        val upgrade = compiled.upgrades.single()
        assertEquals("49.32", upgrade.transferred.known.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString())
        assertEquals("50.68", upgrade.loss.known.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString())
        assertEquals("299.18", LedgerQueries(compiled).report(day + 1, day + 365).amortized.known
            .setScale(2, java.math.RoundingMode.HALF_UP).toPlainString())
        val extended = LedgerQueries(compiled).report(day + 365, day + 425).amortized
        assertEquals(0, upgrade.transferred.known.compareTo(extended.known))
    }

    @Test fun changeCanSurrenderCurrentAndPrepaidRightsAndTracksBothDependencies() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("multiple-sources.jsonl"), LedgerId(newId()))
        repository.open()
        val subscription = Subscription(newId(), "影音", startDay = day, mode = TrackingMode.MANUAL)
        val first = Payment(newId(), subscription.id, day - 10, day - 10, day + 10, Money("100", "CNY"), planName = "Lite")
        val prepaid = Payment(newId(), subscription.id, day - 1, day + 10, day + 30, Money("100", "CNY"), planName = "Lite")
        commit(repository, state(repository).copy(subscriptions = mapOf(subscription.id to subscription),
            payments = listOf(first, prepaid).associateBy(Payment::id)))
        val target = Payment(newId(), subscription.id, day, day, day + 30, Money("200", "CNY"), planName = "Pro",
            upgrade = PlanUpgrade(first.id, "Lite", Money("130", "CNY"), additionalSources = listOf(prepaid.id)))
        commit(repository, state(repository).savePayment(target, null))
        val result = ready(repository).upgrades.single()
        assertEquals(0, result.remaining.known.compareTo("150".toBigDecimal()))
        assertEquals(0, result.transferred.known.compareTo("130".toBigDecimal()))
        assertEquals(0, result.loss.known.compareTo("20".toBigDecimal()))
        assertEquals(0, result.sources.single { it.entitlement.value == first.id }.transferred.known.compareTo("50".toBigDecimal()))
        assertEquals(0, result.sources.single { it.entitlement.value == prepaid.id }.transferred.known.compareTo("80".toBigDecimal()))
        assertEquals(target.upgrade, state(repository).payments.getValue(target.id).upgrade)
        val specified = target.copy(upgrade = requireNotNull(target.upgrade).copy(sourceTransfers = mapOf(first.id to Money("30", "CNY"), prepaid.id to Money("100", "CNY"))))
        commit(repository, state(repository).savePayment(specified, target))
        val allocation = ready(repository).upgrades.single()
        assertEquals(0, allocation.sources.single { it.entitlement.value == first.id }.loss.known.compareTo("20".toBigDecimal()))
        assertEquals(0, allocation.sources.single { it.entitlement.value == prepaid.id }.loss.known.signum())
        assertEquals(specified.upgrade, state(repository).payments.getValue(target.id).upgrade)
        val excessive = specified.copy(upgrade = requireNotNull(specified.upgrade).copy(sourceTransfers = mapOf(first.id to Money("60", "CNY"), prepaid.id to Money("70", "CNY"))))
        assertTrue(runCatching { commit(repository, state(repository).savePayment(excessive, specified)) }.exceptionOrNull() is IllegalArgumentException)
        val removal = state(repository).removePaymentWithUpgrades(prepaid.id)
        assertEquals(setOf(first.id), removal.payments.keys)
        commit(repository, removal)
        assertTrue(ready(repository).upgrades.isEmpty())
    }

    @Test fun historicalRateSurvivesDisplayCurrencySwitchAndRateRemoval() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("currencies.jsonl"), LedgerId(newId()))
        repository.open()
        val rate = Rate("JPY", "20", automatic = true, foreignUnitsPerBase = true)
        commit(repository, state(repository).copy(rates = mapOf("JPY" to rate)))
        assertEquals(rate, state(repository).rates.getValue("JPY"))
        commit(repository, state(repository).switchBase("USD", "7"))
        val switched = state(repository)
        assertEquals(rate, switched.rates.getValue("JPY"))
        val subscription = Subscription(newId(), "外币订阅", startDay = day, mode = TrackingMode.MANUAL)
        val amount = switched.money("1000", "JPY", null)
        val payment = Payment(newId(), subscription.id, day, day, day + 30, amount)
        commit(repository, switched.copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(payment.id to payment)))
        val cash = ready(repository).cash.values.single()
        assertEquals(0, cash.value.known.compareTo(amount.base.toBigDecimal()))
        commit(repository, state(repository).copy(rates = state(repository).rates - "JPY"))
        assertTrue("JPY" !in state(repository).rates)
        assertEquals(amount.base, state(repository).payments.getValue(payment.id).amount?.base)
    }

    @Test fun upgradeWithoutRecordedCashKeepsUnknownNewCostUntilActualPaymentIsAdded() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("unknown-upgrade-cash.jsonl"), LedgerId(newId()))
        repository.open()
        val owner = Subscription(newId(), "升级会员", startDay = day - 10, mode = TrackingMode.MANUAL)
        val original = Payment(newId(), owner.id, day - 10, day - 10, day + 10, Money("100", "CNY"), planName = "原套餐")
        commit(repository, state(repository).copy(subscriptions = mapOf(owner.id to owner), payments = mapOf(original.id to original)))
        val changed = Payment(newId(), owner.id, null, day, day + 30, planName = "新套餐", upgrade = PlanUpgrade(original.id, "原套餐", Money("30", "CNY")))
        commit(repository, state(repository).savePayment(changed, null))
        val unknown = LedgerQueries(ready(repository)).entitlementCost(LedgerId(changed.id))
        assertEquals(0, unknown.known.compareTo("30".toBigDecimal()))
        assertTrue(!unknown.complete)
        val paid = changed.copy(paidDay = day, amount = Money("20", "CNY"))
        commit(repository, state(repository).savePayment(paid, changed))
        val confirmed = LedgerQueries(ready(repository)).entitlementCost(LedgerId(changed.id))
        assertTrue(confirmed.complete)
        assertEquals(0, confirmed.known.compareTo("50".toBigDecimal()))
    }

    private suspend fun commit(repository: LedgerRepository, target: icu.gxb.subtrace.domain.LedgerState) {
        val events = ScreenEventPlanner(ready(repository), LocalDate.ofEpochDay(day), OffsetDateTime.parse("2027-01-01T00:00:00+08:00")).plan(target)
        val preview = requireNotNull(repository.preview("保存表单", LocalDate.ofEpochDay(day), events))
        repository.commit(preview, credentialsConfirmed = true, warningsConfirmed = true)
    }

    private fun ready(repository: LedgerRepository) = (repository.state.value as RepositoryState.Ready).ledger
    private fun state(repository: LedgerRepository) = ScreenLedgerProjection(ready(repository), day).state()
    private val day = LocalDate.of(2027, 1, 1).toEpochDay()
}

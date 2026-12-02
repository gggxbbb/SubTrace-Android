package icu.gxb.subtrace.domain

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionChangesTest {
    @Test
    fun correctingAMemberPlanSurvivesBundleEditsAndOnlyRenamesTheDirectUpgradeSource() {
        val sub = Subscription("music", "音乐", startDay = 10)
        val bundle = Bundle("pass", "联名卡", Money("100", "CNY"), 10, 10, 50, allocationRule = AllocationRule.EQUAL)
        val parts = listOf(BundlePart(sub, 10, 50))
        val purchased = Billing.saveBundle(LedgerState(), bundle, parts)
        val member = purchased.payments.values.single()
        val upgraded = Payment("up", sub.id, 30, 30, 60, Money("150", "CNY"), planName = "Standard",
            upgrade = PlanUpgrade(member.id, "Lite"))
        val later = Payment("later", sub.id, 45, 45, 75, planName = "Premium",
            upgrade = PlanUpgrade(upgraded.id, "Standard"))
        val ledger = purchased.savePayment(upgraded, null).savePayment(later, null)
        val named = member.copy(planName = "家庭版")
        val edited = ledger.savePayment(named, member)
        val saved = Billing.saveBundle(edited, bundle.copy(name = "音乐联名卡"), parts)
        assertEquals(named, saved.payments.getValue(member.id))
        assertEquals(upgraded.copy(upgrade = PlanUpgrade(member.id, "家庭版")), saved.payments.getValue(upgraded.id))
        assertEquals(later, saved.payments.getValue(later.id))
        val cleared = ledger.savePayment(member, member, planNameEdited = true)
        assertEquals(sub.name, cleared.payments.getValue(upgraded.id).upgrade?.previousPlan)
        assertEquals(ledger.copy(payments = ledger.payments + (upgraded.id to upgraded.copy(upgrade = PlanUpgrade(member.id, sub.name)))), cleared)
    }

    @Test
    fun categoryChangeRequiresCurrentMembersAndTheRequestedKindOfDestination() {
        val member = Subscription("video", "视频", "影音", startDay = 10)
        val added = Subscription("music", "音乐", "影音", startDay = 10)
        val destination = Subscription("game", "游戏", "娱乐", startDay = 10)
        val ledger = LedgerState(subscriptions = listOf(member, added, destination).associateBy(Subscription::id)).withCategoryIdentities()
        val source = ledger.categories.values.single { it.name == "影音" }
        val target = ledger.categories.values.single { it.name == "娱乐" }
        val members = setOf(member.id, added.id)

        assertThrows(IllegalArgumentException::class.java) {
            ledger.removeCategory(source, target, setOf(member.id))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ledger.renameCategory(source, target.name)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ledger.removeCategory(source, target.copy(name = "媒体"), members)
        }
        val merged = ledger.removeCategory(source, target, members)
        assertEquals(setOf(target.id), merged.categories.keys)
        assertEquals(3, merged.subscriptions.values.count { it.categoryId == target.id })
    }

    @Test
    fun movesSelectedMembersRetainsEmptyCategoriesAndReportsUsingTheOpenedLedger() {
        val ten = (1..10).map { Subscription("s$it", "订阅 $it", startDay = 1) }
        val first = Payment("p", "s1", 1, 1, 31, Money("30", "CNY"))
        val initial = LedgerState(ten.associateBy(Subscription::id), mapOf(first.id to first))
        val study = SubscriptionCategory("study", "学习")
        val work = SubscriptionCategory("work", "工作")
        val selected = setOf("s1", "s2", "s3")
        val november = initial.createCategory(study).moveCategoryMembers(null, study, selected)
        val december = november.createCategory(work).moveCategoryMembers(study, work, selected)
        assertEquals(7, december.subscriptions.values.count { it.categoryId == null })
        assertEquals(study, december.categories[study.id])
        assertEquals(0, december.subscriptions.values.count { it.categoryId == study.id })
        assertEquals("学习", Reports.calculate(november, 1, 31).categories.single().name)
        assertEquals("工作", Reports.calculate(december, 1, 31).categories.single().name)
        assertThrows(IllegalArgumentException::class.java) { december.moveCategoryMembers(study, work, selected) }
        val renamed = december.renameCategory(work, "办公")
        assertEquals(work.id, renamed.subscriptions.getValue("s1").categoryId)
        assertEquals("办公", renamed.subscriptions.getValue("s1").category)
        val cleared = renamed.removeCategory(renamed.categories.getValue(work.id), null, selected)
        assertEquals(setOf(study.id), cleared.categories.keys)
        assertEquals(10, cleared.subscriptions.values.count { it.categoryId == null })
        assertEquals(first, cleared.payments.getValue(first.id))
    }

    @Test
    fun capturedEntriesProduceTheSameLedgerAndRetriesDoNotDuplicatePayments() {
        val subscription = Subscription("video", "视频", startDay = 10)
        val empty = LedgerState()
        val first = Payment("initial-payment", subscription.id, 11, 10, 40, Money("19", "CNY"))
        val opened = empty.saveSubscription(subscription, null, first)
        assertEquals(opened, empty.saveSubscription(subscription, null, first))
        assertSame(opened, opened.saveSubscription(subscription, null, first))
        assertEquals(subscription, opened.subscriptions.getValue(subscription.id))
        assertEquals(40L, Billing.nextPaymentStart(subscription, opened.payments.values))

        val renewal = Payment("renewal", subscription.id, 41, 40, 70, null)
        val renewed = opened.savePayment(renewal, null)
        assertEquals(renewed, opened.savePayment(renewal, null))
        assertSame(renewed, renewed.savePayment(renewal, null))
        assertEquals(subscription, renewed.subscriptions.getValue(subscription.id))
        assertEquals(70L, Billing.nextPaymentStart(subscription, renewed.payments.values))
        val corrected = renewal.copy(amount = Money("22", "CNY"))
        val known = renewed.savePayment(corrected, renewal)
        assertEquals(2, known.payments.size)
        assertEquals(1, opened.payments.size)
        assertEquals(10L, Billing.nextPaymentStart(subscription, emptyList()))
        assertThrows(IllegalArgumentException::class.java) {
            known.savePayment(renewal.copy(note = "旧表单"), renewal)
        }
    }

    @Test
    fun priceEditRequiresCurrentSharesForLiveAndDetachedPurchases() {
        val known = Subscription("music", "音乐", startDay = 1, standardPrice = Money("15", "CNY"))
        val unknown = known.copy(id = "video", name = "视频", standardPrice = null)
        val parts = listOf(known, unknown).map { BundlePart(it, 1, 31) }
        val bundle = Bundle("live", "联合会员", Money("148", "CNY"), 1, 1, 31)
        val first = Billing.saveBundle(LedgerState(), bundle, parts)
        val detached = Billing.removeBundle(Billing.saveBundle(first, bundle.copy(id = "receipt"), parts), "receipt")
        val removedId = detached.bundleReceipts.getValue("receipt").memberIds.first()
        val state = detached.copy(payments = detached.payments - removedId)
        val priced = unknown.copy(standardPrice = Money("15", "CNY"))
        val changes = Billing.priceAllocationChanges(state, priced)
        assertEquals(listOf("live", "live", "receipt", "receipt"), changes.map { it.bundleId })
        assertEquals(setOf("74"), changes.map { it.amount?.amount }.toSet())
        assertThrows(IllegalArgumentException::class.java) { state.saveSubscription(priced, unknown, null) }
        val concurrent = Billing.saveBundle(state, bundle.copy(id = "extra"), parts)
        assertThrows(IllegalArgumentException::class.java) { concurrent.saveSubscription(priced, unknown, null, changes) }
        val saved = Billing.retainReceiptFacts(state.saveSubscription(priced, unknown, null, changes))
        assertEquals(setOf("74"), saved.payments.values.map { it.amount?.amount }.toSet())
        assertEquals(0, Billing.receiptUnallocated(saved.bundleReceipts.getValue("receipt")).signum())
    }

    @Test
    fun refundPreservesCurrencyAndConversionWhenDisplayCurrencyChanges() {
        val ledger = LedgerState()
        val refund = ledger.money("2", "USD", "14.50")
        val payment = Payment("p", "sub", 1, 1, 10, ledger.money("30", "CNY", null), refund = refund)
        val stored = Json.encodeToString(payment)
        assertEquals(refund, Json.decodeFromString<Payment>(stored).refund)
        val afterSwitch = ledger.switchBase("EUR", "8")
        assertEquals("USD", payment.refund?.currency)
        assertEquals("2", payment.refund?.amount)
        assertEquals("14.5", payment.refund?.entryBase)
        assertEquals(0, afterSwitch.fx.display(Billing.paidNet(payment)).compareTo("1.9375".toBigDecimal()))
    }
}

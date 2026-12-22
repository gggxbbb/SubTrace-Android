package icu.gxb.subtrace.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.saveFieldTemplate
import icu.gxb.subtrace.domain.saveSubscription
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LegacyStoreMigrationSampleTest {
    @Test fun exportActualFormatSixDatabaseWithCompleteHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-sample-v6.db"
        context.deleteDatabase(databaseName)
        val output = requireNotNull(context.getExternalFilesDir(null)).resolve("migration-sample-v6").apply { mkdirs() }
        val database = Room.databaseBuilder(context, LedgerDatabase::class.java, databaseName).build()
        val category = SubscriptionCategory("89f00bf7-2319-4e14-8a26-29d08649f7c0", "影音")
        val template = FieldTemplate("server-template", "服务器", listOf(
            FieldDefinition("region", "区域", FieldType.TEXT),
            FieldDefinition("credential", "API 密钥", FieldType.TEXT),
        ))
        val photo = SubscriptionIcon.Photo.fromPixels(IntArray(128 * 128) { 0xff305080.toInt() })
        val subscription = Subscription("streaming", "影音服务", category = category.name, startDay = START,
            categoryId = category.id, standardPrice = Money("300", "CNY"), icon = photo, linkedPackage = "example.streaming")
        val dateOnly = Subscription("date-only", "只记到期日", startDay = START, mode = TrackingMode.DATE_ONLY, expiryDay = START + 25)
        val lifetime = Subscription("lifetime-service", "永久工具", startDay = START)
        val server = Subscription("server", "服务器", startDay = START, templateId = template.id,
            fieldValues = mapOf(template.id to mapOf("region" to "上海", "credential" to "fixture-local-value")))
        val first = Payment("first", subscription.id, START, START, START + 365, Money("300", "CNY"),
            planName = "Basic", refund = Money("20", "CNY"))
        val upgraded = Payment("upgraded", subscription.id, START + 120, START + 120, START + 485, Money("150", "CNY"),
            planName = "Plus", upgrade = PlanUpgrade(first.id, "Basic", Money("90", "CNY")))
        val lifetimePayment = Payment("lifetime-payment", lifetime.id, START, START, null, Money("200", "CNY"),
            refund = Money("10", "CNY"), lifetime = true, refundDay = START + 10)
        val unknownPayment = Payment("unknown", server.id, START, START, START + 30)
        val bundle = Bundle("joint", "联合会员", Money("100", "CNY"), START, START, START + 30)
        val firstMember = Subscription("member-a", "音乐", startDay = START, standardPrice = Money("35", "CNY"))
        val secondMember = Subscription("member-b", "视频", startDay = START)
        var timestamp = 1_794_000_000_000L
        val writer = "d3d7c990-e733-4c85-9bc5-3f9d2cf47fc0"

        val expected = LedgerStore(database, writer) { timestamp++ }.use { store ->
            store.update("登记既有订阅") { state -> state.copy(
                subscriptions = listOf(subscription, dateOnly, lifetime).associateBy(Subscription::id),
                categories = mapOf(category.id to category),
                payments = listOf(first, lifetimePayment).associateBy(Payment::id),
            ) }
            val initial = store.history.first().single().id
            store.updateWithReceipt("登记服务器和字段", reviewCredentials = { true }) { state ->
                state.saveFieldTemplate(template, null).saveSubscription(server, null, unknownPayment)
            }
            store.update("套餐折算升级") { state -> state.copy(payments = state.payments + (upgraded.id to upgraded)) }
            store.update("购买联合会员") { state -> Billing.saveBundle(state, bundle, listOf(
                BundlePart(firstMember, START, START + 30), BundlePart(secondMember, START, START + 10),
            )) }
            store.update("补录标准价") { state -> state.copy(subscriptions = state.subscriptions +
                (secondMember.id to secondMember.copy(standardPrice = Money("20", "CNY")))) }
            store.update("解散联合会员") { Billing.removeBundle(it, bundle.id) }
            val latest = store.state.first().subscriptions.getValue(subscription.id)
            val receipt = requireNotNull(store.updateWithReceipt("暂时修改名称") { state ->
                state.saveSubscription(latest.copy(name = "影音服务新名称"), latest, null)
            })
            assertTrue(store.undoRevision(receipt))
            store.restore(store.previewRestore(initial, RecordRef(RecordKind.SUBSCRIPTION, dateOnly.id)))
            val backup = store.exportBackup()
            val parsed = store.parseBackup(backup)
            assertEquals(6, parsed.archive.format)
            assertEquals(store.state.first(), parsed.records.toState())
            assertTrue(parsed.credentialLocations.isNotEmpty())
            File(output, "ledger-format-6.json").writeText(backup)
            store.snapshot.first()
        }
        val reopened = Room.databaseBuilder(context, LedgerDatabase::class.java, databaseName).build()
        LedgerStore(reopened, writer).use { store -> assertEquals(expected, store.snapshot.first()) }
        val exportedDatabase = context.getDatabasePath(databaseName).copyTo(File(output, "ledger-room-v2.db"), overwrite = true)
        val copyName = "migration-sample-copy.db"
        context.deleteDatabase(copyName)
        exportedDatabase.copyTo(context.getDatabasePath(copyName))
        val copied = Room.databaseBuilder(context, LedgerDatabase::class.java, copyName).build()
        LedgerStore(copied, writer).use { store -> assertEquals(expected, store.snapshot.first()) }
    }

    private companion object { const val START = 20_700L }
}

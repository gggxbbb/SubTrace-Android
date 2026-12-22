package icu.gxb.subtrace.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.domain.switchBase
import icu.gxb.subtrace.platform.ExchangeUpdates
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CurrencyLedgerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun store() = LedgerStore.openJournal(File(instrumentation.targetContext.cacheDir, "ledger-tests/${newId()}"), newId())

    @Test
    fun switchingCurrencyAfterImportPreservesHistoryAndRecordedAmounts() = runBlocking {
        val original = store().use { initial ->
            val day = 20_700L
            val subscription = Subscription(newId(), "音乐", startDay = day)
            initial.update("登记订阅和付款") { state ->
                val payment = Payment(newId(), subscription.id, day, day, day + 30, state.money("70", "CNY", null))
                state.copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(payment.id to payment))
            }
            initial.exportBackup()
        }
        store().use { ledger ->
            val backup = ledger.parseBackup(original)
            ledger.applyImport(ledger.previewImport(backup))
            ledger.update("切换为美元") { it.switchBase("USD", "7") }
            val switched = ledger.snapshot.first()
            val amount = requireNotNull(switched.state.payments.values.single().amount)
            assertEquals("70", amount.entryBase)
            assertEquals("CNY", amount.entryCurrency)
            assertEquals("10", switched.state.fx.inputBase(amount))
            val changes = switched.history.first().changes.map { it.record.kind }.toSet()
            assertEquals(setOf(RecordKind.RATE, RecordKind.FX_SETTINGS), changes)
            assertEquals(backup.headId, switched.history.first().parents.single())
            val exported = ledger.exportBackup()
            assertEquals(backup.eventBackup!!.inspection.revisions.map { it.header.id },
                ledger.parseBackup(exported).eventBackup!!.inspection.revisions.take(backup.revisionCount).map { it.header.id })
            store().use { second ->
                second.applyImport(second.previewImport(second.parseBackup(exported)))
                assertEquals(switched, second.snapshot.first())
            }
            ledger.applyImport(ledger.previewImport(backup))
            assertEquals("CNY", ledger.state.first().fx.baseCurrency)
            assertEquals(4, ledger.history.first().size)
            val again = ledger.previewImport(backup)
            assertEquals(ImportKind.OLDER, again.kind)
            assertTrue(again.changes.isEmpty())
            ledger.applyImport(again)
            assertEquals(4, ledger.history.first().size)
        }
    }

    @Test
    fun ignoresInFlightQuotesForChangedCurrenciesIncludingDisableThenEnable() = runBlocking {
        store().use { ledger ->
            val first = Rate("USD", "7", automatic = true)
            val other = Rate("EUR", "8", automatic = true)
            ledger.update("添加自动汇率") { it.copy(rates = mapOf("USD" to first, "EUR" to other)) }
            val pending = ledger.currencyRequest()
            ledger.update("关闭自动刷新") { it.copy(rates = it.rates + ("USD" to first.copy(automatic = false))) }
            ledger.update("重新启用美元自动刷新") { it.copy(rates = it.rates + ("USD" to first)) }
            val quotes = mapOf("USD" to "0.2".toBigDecimal(), "EUR" to "0.1".toBigDecimal())
            assertEquals(setOf("EUR"), ledger.applyCurrencyQuotes(pending, quotes))
            assertEquals(first, ledger.state.first().rates.getValue("USD"))
            assertEquals(0, "10".toBigDecimal().compareTo(ledger.state.first().rates.getValue("EUR").toBase.toBigDecimal()))
            val head = ledger.history.first().first().id
            assertTrue(ledger.applyCurrencyQuotes(pending, quotes).isEmpty())
            assertEquals(head, ledger.history.first().first().id)
        }
    }

    @Test
    fun configuredServiceUpdatesAutomaticQuotesThroughJsonl() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("exchangeNetwork") == "true")
        store().use { ledger ->
            val usd = Rate("USD", "1", automatic = true)
            val eur = Rate("EUR", "2")
            ledger.update("设置自动与手动币对") { it.copy(rates = mapOf("USD" to usd, "EUR" to eur)) }
            val result = ExchangeUpdates.refresh(ledger)
            assertEquals(1, result.updated)
            assertTrue(result.missing.isEmpty())
            val state = ledger.state.first()
            val refreshed = state.rates.getValue("USD")
            assertTrue(refreshed.toBase.toBigDecimal().signum() > 0)
            assertEquals(eur, state.rates.getValue("EUR"))
            val purchase = state.money("1", "USD", null)
            assertEquals("CNY", purchase.entryCurrency)
            assertEquals(refreshed.toBase.toBigDecimal().setScale(2, java.math.RoundingMode.HALF_UP),
                purchase.entryBase.toBigDecimal().setScale(2))
        }
    }

}

package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LedgerEventCodecTest {
    @Test fun paymentPreservesKnownOriginalMoneyWithUnknownBookingAcrossEncoding() {
        val payment = LedgerEventPayload.CashPay(subscription = id(), on = BusinessDate("2026-12-22"),
            amount = RecordedAmount.Known(DecimalValue("300"), CurrencyCode("USD")), source = CashSource.MANUAL)
        val event = LedgerEventCodec.encode(id(), payment)
        assertEquals("cash.pay", event.type)
        assertEquals(1, event.v)
        assertEquals(JsonObject(mapOf("kind" to JsonPrimitive("known"), "value" to JsonPrimitive("300"),
            "currency" to JsonPrimitive("USD"))), event.data.getValue("amount"))
        assertEquals(payment, LedgerEventCodec.decode(event))
    }

    @Test fun unknownFreeAndPendingAreDistinctAndRetainTheirOriginalMeaning() {
        val amounts = listOf(RecordedAmount.UserUnknown, RecordedAmount.Pending,
            RecordedAmount.Known(DecimalValue("0"), CurrencyCode("CNY")))
        val events = amounts.map { amount ->
            LedgerEventCodec.encode(id(), LedgerEventPayload.CashPay(subscription = id(), on = BusinessDate("2026-12-22"),
                amount = amount, source = CashSource.MANUAL))
        }
        assertEquals(3, events.map { it.data.getValue("amount") }.distinct().size)
        assertEquals(amounts, events.map { (LedgerEventCodec.decode(it) as LedgerEventPayload.CashPay).amount })
    }

    @Test fun strictCodecSupportsMetadataEventsAndRefusesUnknownSchemas() {
        val category = CategoryCreate(id(), "影音")
        val event = LedgerEventCodec.encode(id(), category)
        assertEquals("category.create", event.type)
        assertEquals(category, LedgerEventCodec.decode(event))
        assertThrows(UnsupportedLedgerEvent::class.java) { LedgerEventCodec.decode(event.copy(v = 2)) }
        assertThrows(UnsupportedLedgerEvent::class.java) { LedgerEventCodec.decode(event.copy(type = "category.new_feature")) }
    }

    @Test fun invalidAmountsAndServiceIntervalsFailBeforeWritingAnEvent() {
        assertThrows(IllegalArgumentException::class.java) { DecimalValue("1e3") }
        assertThrows(IllegalArgumentException::class.java) { RecordedAmount.Known(DecimalValue("-1"), CurrencyCode("CNY")) }
        assertThrows(IllegalArgumentException::class.java) {
            LedgerEventPayload.EntitlementGrant(id(), id(), EntitlementKind.FINITE, BusinessDate("2026-12-23"), BusinessDate("2026-12-22"))
        }
        val refund = LedgerEventCodec.encode(id(), LedgerEventPayload.CashRefund(id(), BusinessDate("2026-12-22"),
            amount = RecordedAmount.Known(DecimalValue("5"), CurrencyCode("CNY")), purpose = RefundPurpose.PAST_SERVICE))
        assertThrows(IllegalArgumentException::class.java) { LedgerEventCodec.decode(refund.copy(data = JsonObject(refund.data - "on"))) }
    }

    private fun id() = LedgerId(newId())
}

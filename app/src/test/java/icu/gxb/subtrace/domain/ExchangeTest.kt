package icu.gxb.subtrace.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse

class ExchangeTest {
    @Test
    fun quotedPurchaseReplaysTheCurrencySwitchesConfirmedForTheQuoteAndForThePurchase() {
        val quoted = LedgerState().switchBase("USD", "7").switchBase("JPY", "0.01")
        val market = quoted.fx.rate("EUR", "0.008".toBigDecimal(), automatic = true, inverse = true)
        val booked = quoted.copy(rates = mapOf("EUR" to market)).switchBase("KWD", "350")
        val money = booked.money("4", "EUR", null)
        val json = Json { encodeDefaults = true }
        val fields = json.encodeToJsonElement(money).jsonObject
        val terms = fields.getValue("terms").jsonObject
        assertEquals(setOf("amount", "currency", "terms"), fields.keys)
        assertEquals(setOf("currency", "switches", "quote", "fractionDigits"), terms.keys)
        val quote = terms.getValue("quote").jsonObject
        assertEquals(setOf("currency", "quote", "automatic", "quotedIn", "switches", "foreignUnitsPerBase"), quote.keys)
        val quoteSwitches = listOf(CurrencySwitch("USD", "7"), CurrencySwitch("JPY", "0.01"))
        assertEquals(json.encodeToJsonElement(quoteSwitches), quote.getValue("switches"))
        assertEquals(json.encodeToJsonElement(quoteSwitches + CurrencySwitch("KWD", "350")), terms.getValue("switches"))
        assertEquals("\"0.008\"", quote.getValue("quote").toString())
        assertEquals(setOf("apiTemplate", "switches"), json.encodeToJsonElement(booked.fx).jsonObject.keys)
        val replayed = json.decodeFromString<Money>(fields.toString())
        assertEquals(money, replayed)
        assertEquals("1.429", replayed.entryBase)
        assertEquals("35.0105", replayed.base)
        val manual = booked.money("4", "EUR", "1.5")
        val manualTerms = json.encodeToJsonElement(manual).jsonObject.getValue("terms").jsonObject
        assertEquals(setOf("currency", "switches", "settled"), manualTerms.keys)
        assertEquals("36.75", json.decodeFromString<Money>(json.encodeToString(manual)).base)
    }

    @Test
    fun historicalRatesStayFixedAcrossQuotesAndSwitches() {
        val original = LedgerState(rates = mapOf("USD" to Rate("USD", "7", true)))
        val first = original.money("10", "USD", null)
        assertEquals("70", first.base)
        assertEquals(original.rates.getValue("USD"), first.terms.quote)
        val dollars = original.switchBase("USD", "7")
        assertEquals("10", dollars.fx.inputBase(first))
        val purchase = dollars.money("3", "USD", null)
        assertEquals("21", purchase.base)
        assertEquals("USD", purchase.entryCurrency)
        assertEquals("3", purchase.entryBase)
        val newerQuote = dollars.copy(rates = dollars.rates + ("EUR" to Rate("EUR", "8")))
        val euros = newerQuote.money("5", "EUR", "6")
        assertEquals("42", euros.base)
        assertEquals("6", euros.terms.settled)
        val updated = newerQuote.copy(rates = newerQuote.rates + ("EUR" to Rate("EUR", "9")))
        assertEquals(euros, updated.money("5", "EUR", null, previous = euros))
        assertEquals(euros, updated.money("5.00", "EUR", updated.fx.inputBase(euros), euros))
        assertEquals("6.43", updated.money("5", "EUR", null).entryBase)
        val yuan = updated.switchBase("CNY", "0.2")
        assertEquals("50", yuan.fx.inputBase(first))
        assertEquals("30", yuan.fx.inputBase(euros))
        assertEquals("USD", euros.entryCurrency)
        assertEquals("6", euros.entryBase)
    }

    @Test
    fun moneyEntryChecksCurrencyPrecisionWithoutChangingHistoricalAmountsOrRates() {
        val ledger = LedgerState()
        assertThrows(IllegalArgumentException::class.java) { ledger.money("1e3", "CNY", null) }
        assertThrows(IllegalArgumentException::class.java) { ledger.money("0.0049", "CNY", null) }
        assertThrows(IllegalArgumentException::class.java) { ledger.money("1.5", "JPY", "5") }
        assertThrows(IllegalArgumentException::class.java) { ledger.money("1", "KWD", "1.007") }
        assertEquals("0.005", ledger.money("0.005", "KWD", "0.12").amount)
        assertEquals("4", ledger.money("4.00", "JPY", "0.20").amount)
        val legacy = Money("0.0049", "CNY")
        assertEquals(legacy, ledger.money(legacy.amount, legacy.currency, null, legacy))
        assertEquals("0.01", ledger.money("0.01", legacy.currency, null, legacy).amount)
    }

    @Test
    fun snapshotsAndQuotesUseCurrentCurrencyPrecision() {
        val yen = LedgerState().switchBase("JPY", "0.05")
            .copy(rates = mapOf("USD" to Rate("USD", "7.039")))
        val paid = yen.money("1", "USD", null)
        assertEquals("141", paid.entryBase)
        assertEquals("7.05", paid.base)
        val apportioned = yen.money("3", "USD", "420").allocatedPortion("1".toBigDecimal(), "7".toBigDecimal())
        assertEquals("1", apportioned.amount)
        assertEquals("USD", apportioned.currency)
        assertEquals("7", apportioned.base)
        assertEquals("JPY", apportioned.entryCurrency)
        assertEquals("140", apportioned.entryBase)
        assertFalse("allocatedBase" in Json.encodeToJsonElement(apportioned).jsonObject)
        assertThrows(IllegalArgumentException::class.java) { yen.switchBase("USD", "0") }
        assertThrows(IllegalArgumentException::class.java) { yen.fx.copy(apiTemplate = "https://example.org/quotes").validate() }
    }
}

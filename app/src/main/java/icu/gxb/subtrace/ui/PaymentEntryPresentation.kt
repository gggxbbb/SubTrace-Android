package icu.gxb.subtrace.ui

import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.requireCurrencyPrecision

internal data class InvoiceCredit(val value: String?, val error: String?)

internal fun renewalDailySummary(ledger: CompiledLedger, entryId: String, today: Long): List<Pair<String, String>> {
    val daily = LedgerQueries(ledger).renewalDaily(LedgerId(entryId), today) ?: return emptyList()
    val currency = ledger.exchange.display.code.value
    return listOf(
        "本期日均" to daily.current.amountText(currency),
        "下期日均" to daily.next.amountText(currency),
        "合并剩余日均" to (daily.combined?.amountText(currency) ?: "服务间隔，分段计算"),
    )
}

internal fun invoiceCredit(invoice: String, amount: String, currency: String): InvoiceCredit {
    var value: String? = null
    val error = if (invoice.isBlank()) null else inputError {
        val gross = enteredDecimal(invoice, "成交金额")
        requireCurrencyPrecision(gross, currency)
        val difference = gross - enteredDecimal(amount, "本次实付")
        require(difference.signum() >= 0) { "成交金额须大于或等于本次实付" }
        value = difference.stripTrailingZeros().toPlainString()
    }
    return InvoiceCredit(value, error)
}

internal fun paymentUpgradeSummary(row: Payment, previousPlan: String, nextPlan: String, ledger: CompiledLedger?): List<Pair<String, String>> {
    val result = listOfNotNull(
        "${previousPlan.trim()} 至 ${dateText(row.startDay)}",
        row.upgrade?.merchantCredit?.let { "商户抵扣 ${moneyText(it)}" },
        row.upgrade?.compensatedDays?.let { "折算 $it 天" },
        row.amount?.let { "本次实付 ${moneyText(it)}" },
        if (row.lifetime) "${nextPlan.trim()} · ${servicePeriodText(row.startDay, row.endDay)}"
        else "${nextPlan.trim()} 至 ${dateText(requireNotNull(row.endDay))}",
    )
    val summary = listOf("升级后" to result.joinToString("，"))
    if (ledger == null) return summary
    val target = LedgerId(row.id)
    val currencyCode = ledger.exchange.display.code.value
    val change = ledger.upgrades.single { it.target == target }
    return summary + listOf(
        "旧权益转入成本" to ledgerValueText(ledger.exchange.displayValue(change.transferred), currencyCode),
        "升级未抵扣成本" to ledgerValueText(ledger.exchange.displayValue(change.loss), currencyCode),
        "新套餐成本" to ledgerValueText(LedgerQueries(ledger).entitlementCost(target), currencyCode),
    )
}

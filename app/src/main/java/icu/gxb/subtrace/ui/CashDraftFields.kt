package icu.gxb.subtrace.ui

import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import icu.gxb.subtrace.data.eventlog.CashDraft
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.originalCurrencyCode
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.domain.requireCurrencyPrecision

internal enum class CashEntryMode(val label: String) {
    FREE("免费"),
    UNRECORDED("暂不登记实付"),
    KNOWN("已知实付金额"),
    PENDING("实付金额待确认"),
    USER_UNKNOWN("已付款，金额不记"),
    UNCONVERTED("已知原币，折算待确认"),
}

internal fun cashDraft(state: LedgerState, mode: CashEntryMode, paidDay: Long, amount: String, currency: String,
    base: String, pendingReminder: Long?, previous: Money? = null): CashDraft? = when (mode) {
    CashEntryMode.FREE, CashEntryMode.UNRECORDED -> null
    CashEntryMode.KNOWN -> state.money(amount, currency, base, previous).let { money ->
        CashDraft(paidDay, RecordedAmount.Known(DecimalValue(money.amount), CurrencyCode(money.currency)), money)
    }
    CashEntryMode.PENDING -> CashDraft(paidDay, RecordedAmount.Pending, pendingReminderDay = pendingReminder)
    CashEntryMode.USER_UNKNOWN -> CashDraft(paidDay, RecordedAmount.UserUnknown)
    CashEntryMode.UNCONVERTED -> {
        val code = originalCurrencyCode(currency)
        val original = enteredDecimal(amount, "原币金额")
        requireCurrencyPrecision(original, code)
        require(code != state.fx.baseCurrency && code != "CNY") { "请选择需要补录折算依据的外币" }
        CashDraft(paidDay, RecordedAmount.Known(DecimalValue(original.plain()), CurrencyCode(code)))
    }
}

@Composable
internal fun CashDraftFields(mode: CashEntryMode, paidDay: Long, amount: String, currency: String, base: String, pendingReminder: Long?,
    chooseMode: (CashEntryMode) -> Unit, chooseDay: (Long) -> Unit, setAmount: (String) -> Unit, setCurrency: (String) -> Unit,
    setBase: (String) -> Unit, setReminder: (Long?) -> Unit) {
    SelectField("付款情况", mode, CashEntryMode.entries, CashEntryMode::label, chooseMode)
    if (mode !in setOf(CashEntryMode.FREE, CashEntryMode.UNRECORDED)) DateField("付款日期", paidDay, change = chooseDay)
    if (mode in setOf(CashEntryMode.KNOWN, CashEntryMode.UNCONVERTED)) {
        MoneyFields("实付金额", amount, setAmount, currency, setCurrency, base, setBase, showConversion = mode != CashEntryMode.UNCONVERTED)
    }
    if (mode == CashEntryMode.PENDING) {
        DateField("补录提醒日期（可留空）", pendingReminder) { setReminder(it) }
        if (pendingReminder != null) TextButton(onClick = { setReminder(null) }) { Text("清除补录提醒") }
    }
}

package icu.gxb.subtrace.ui

import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import icu.gxb.subtrace.data.eventlog.CashDraft
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.CashIssue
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
        require(code != "CNY") { "请选择需要补录折算依据的外币" }
        CashDraft(paidDay, RecordedAmount.Known(DecimalValue(original.plain()), CurrencyCode(code)))
    }
}

internal fun ordinaryCashDraft(state: LedgerState, issue: CashEntryMode?, day: Long, amount: String,
    currency: String, base: String, reminder: Long?, previous: Money? = null): CashDraft? = cashDraft(
    state, if (amount.isBlank()) issue?.takeIf { it == CashEntryMode.PENDING || it == CashEntryMode.USER_UNKNOWN }
        ?: CashEntryMode.UNRECORDED else if (issue == CashEntryMode.UNCONVERTED && currency != "CNY") issue else CashEntryMode.KNOWN,
    day, amount, currency, base, reminder, previous,
)

internal fun CashDraft.cashIssue(): CashIssue? = when (val recorded = original) {
    RecordedAmount.Pending -> CashIssue.Pending(pendingReminderDay)
    is RecordedAmount.Known -> if (booked == null) CashIssue.Unconverted(recorded.value.value, recorded.currency.value) else null
    RecordedAmount.UserUnknown -> null
}

@Composable
internal fun CashIssueOptions(amount: String, currency: String, issue: CashEntryMode?, reminder: Long?,
    choose: (CashEntryMode?) -> Unit, setReminder: (Long?) -> Unit) {
    val modes = if (amount.isBlank()) listOf(CashEntryMode.PENDING, CashEntryMode.USER_UNKNOWN)
        else if (currency != "CNY") listOf(CashEntryMode.UNCONVERTED) else emptyList()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mode in modes) FilterChip(issue == mode, { choose(mode.takeUnless { it == issue }) }, label = { Text(mode.label) })
    }
    if (amount.isBlank() && issue == CashEntryMode.PENDING) {
        DateField("补录提醒日期（可留空）", reminder) { setReminder(it) }
        if (reminder != null) TextButton(onClick = { setReminder(null) }) { Text("清除补录提醒") }
    }
}

@Composable
internal fun CashDraftFields(mode: CashEntryMode, paidDay: Long, amount: String, currency: String, base: String, pendingReminder: Long?,
    chooseMode: (CashEntryMode) -> Unit, chooseDay: (Long) -> Unit, setAmount: (String) -> Unit, setCurrency: (String) -> Unit,
    setBase: (String) -> Unit, setReminder: (Long?) -> Unit, modes: List<CashEntryMode> = CashEntryMode.entries,
    dateLabel: String = "付款日期", amountLabel: String = "实付金额", allowReminder: Boolean = true,
    modeLabel: String = "付款情况", labelForMode: (CashEntryMode) -> String = CashEntryMode::label) {
    SelectField(modeLabel, mode, modes, labelForMode, chooseMode)
    if (mode !in setOf(CashEntryMode.FREE, CashEntryMode.UNRECORDED)) DateField(dateLabel, paidDay, change = chooseDay)
    if (mode in setOf(CashEntryMode.KNOWN, CashEntryMode.UNCONVERTED)) {
        MoneyFields(amountLabel, amount, setAmount, currency, setCurrency, base, setBase, showConversion = mode != CashEntryMode.UNCONVERTED)
    }
    if (mode == CashEntryMode.PENDING && allowReminder) {
        DateField("补录提醒日期（可留空）", pendingReminder) { setReminder(it) }
        if (pendingReminder != null) TextButton(onClick = { setReminder(null) }) { Text("清除补录提醒") }
    }
}

package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.currencyFractionDigits
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

internal val LocalLedger = compositionLocalOf { LedgerState() }

@Composable
internal fun ScrollPage(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
internal fun LoadingLedger() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
internal fun EmptyPage(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun TextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
    error: String? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        enabled = enabled, modifier = Modifier.fillMaxWidth(), singleLine = true,
        isError = error != null,
        supportingText = error?.let { message -> { Text(message) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}

@Composable
internal fun <T> SelectField(label: String, current: T, choices: List<T>, display: (T) -> String, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f))
            Text(display(current))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            choices.forEach { value ->
                DropdownMenuItem(text = { Text(display(value)) }, onClick = {
                    expanded = false
                    select(value)
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(label: String, day: Long?, change: (Long) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(if (day == null) "选择日期" else dateText(day))
    }
    if (picking) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = (day ?: BeijingCalendar.today()) * MILLIS_PER_DAY)
        DatePickerDialog(onDismissRequest = { picking = false }, confirmButton = {
            TextButton(enabled = picker.selectedDateMillis != null, onClick = {
                picker.selectedDateMillis?.let { change(Math.floorDiv(it, MILLIS_PER_DAY)) }
                picking = false
            }) { Text("确定") }
        }, dismissButton = { TextButton(onClick = { picking = false }) { Text("取消") } }) {
            DatePicker(picker)
        }
    }
}

@Composable
internal fun MoneyFields(
    label: String,
    amount: String,
    setAmount: (String) -> Unit,
    currency: String,
    setCurrency: (String) -> Unit,
    base: String,
    setBase: (String) -> Unit,
    baseHint: String? = null,
    error: String? = null,
    currencyLabel: String = "币种",
    conversionLabel: String? = null,
) {
    val ledger = LocalLedger.current
    val main = ledger.fx.baseCurrency
    val code = currency.trim().uppercase(java.util.Locale.ROOT)
    val rate = ledger.rates[code]
    TextField(label, amount, setAmount, KeyboardType.Decimal, error = error)
    TextField(currencyLabel, currency, setCurrency)
    if (code.isNotEmpty() && code != main) {
        TextField(conversionLabel ?: "折算金额（$main）", base, setBase, KeyboardType.Decimal)
        val hint = if (rate != null) {
            val exchangeRate = ledger.fx.display(rate.toBase.toBigDecimal())
            "1 $code = ${exchangeRate.stripTrailingZeros().toPlainString()} $main"
        } else baseHint
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1.25f))
    }
}

@Composable
internal fun ConfirmDialog(title: String, message: String, confirm: String, dismiss: () -> Unit, go: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = go) { Text(confirm) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun SaveButton(busy: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("保存") }
}

internal fun dateText(day: Long): String = LocalDate.ofEpochDay(day).toString()

internal fun decimalText(value: BigDecimal): String = value.setScale(2, RoundingMode.HALF_UP).toPlainString()

internal fun displayAmount(amount: BigDecimal, currency: String): String {
    val value = amount.setScale(currencyFractionDigits(currency), RoundingMode.HALF_UP).toPlainString()
    return when (currency) {
        "CNY" -> "¥$value"
        "USD" -> "US$$value"
        else -> "$currency $value"
    }
}

internal fun moneyText(value: Money?): String = when {
    value == null -> "金额待补录"
    value.currency == value.entryCurrency -> displayAmount(value.entryBase.toBigDecimal(), value.entryCurrency)
    else -> "${displayAmount(value.amount.toBigDecimal(), value.currency)}（${displayAmount(value.entryBase.toBigDecimal(), value.entryCurrency)}）"
}

internal fun cycleText(unit: CycleUnit): String = when (unit) {
    CycleUnit.DAY -> "日"
    CycleUnit.WEEK -> "周"
    CycleUnit.MONTH -> "月"
    CycleUnit.YEAR -> "年"
    CycleUnit.FIXED_DAYS -> "固定天数"
}

private const val MILLIS_PER_DAY = 86_400_000L

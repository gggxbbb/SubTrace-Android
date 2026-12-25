package icu.gxb.subtrace.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error as describeError
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.currencyFractionDigits
import icu.gxb.subtrace.domain.editableServiceDates
import icu.gxb.subtrace.domain.editableYears
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.Locale

internal val LocalLedger = compositionLocalOf { LedgerState() }

@Composable
internal fun ScrollPage(scrollState: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val side = if (maxWidth >= 600.dp) 24.dp else 16.dp
        Column(
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(scrollState)
                .padding(start = side, end = side, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LoadingLedger() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ContainedLoadingIndicator(Modifier.semantics { contentDescription = "正在加载账本" })
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EmptyPage(
    message: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (icon != null) {
                Surface(shape = MaterialShapes.SoftBurst.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Icon(icon, null, Modifier.padding(18.dp).size(32.dp))
                }
            }
            Text(message, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            if (onAction != null && actionLabel != null) {
                FilledTonalButton(onClick = onAction, shapes = ButtonDefaults.shapes()) { Text(actionLabel) }
            }
        }
    }
}

@Composable
internal fun Section(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized,
        color = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun ManagementAction(label: String, icon: ImageVector, index: Int, count: Int,
                             enabled: Boolean, destructive: Boolean = false, supporting: String? = null, onClick: () -> Unit) {
    val errorColor = MaterialTheme.colorScheme.error.takeIf { destructive && enabled }
    SegmentedListItem(onClick = onClick, enabled = enabled, shapes = ListItemDefaults.segmentedShapes(index, count),
        supportingContent = supporting?.let { { Text(it) } },
        leadingContent = { Icon(icon, null, tint = errorColor ?: LocalContentColor.current) }) {
        Text(label, color = errorColor ?: LocalContentColor.current)
    }
}

@Composable
internal fun FormGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) Section(title)
            content()
        }
    }
}

@Composable
internal fun TextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
    error: String? = null,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Next,
    onImeAction: (() -> Unit)? = null,
    checkCredentials: Boolean = keyboard == KeyboardType.Text || keyboard == KeyboardType.Uri,
    singleLine: Boolean = true,
) {
    val focus = LocalFocusManager.current
    val softwareKeyboard = LocalSoftwareKeyboardController.current
    val notice = LocalCredentialNotice.current
    val fieldError = error ?: if (checkCredentials) credentialFieldWarning(value, label) else null
    OutlinedTextField(
        value = value,
        onValueChange = {
            if (checkCredentials) notice()
            onChange(it)
        },
        label = { Text(label) },
        enabled = enabled, modifier = modifier.fillMaxWidth().semantics { if (fieldError != null) describeError(fieldError) }, singleLine = singleLine,
        isError = fieldError != null,
        supportingText = fieldError?.let { message -> { Text(message) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onNext = { if (onImeAction != null) onImeAction() else focus.moveFocus(FocusDirection.Next) },
            onDone = { if (onImeAction != null) onImeAction() else softwareKeyboard?.hide() },
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SelectField(label: String, current: T, choices: List<T>, display: (T) -> String, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(value = display(current), onValueChange = {}, readOnly = true, singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth())
        ExposedDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            choices.forEachIndexed { index, value ->
                SelectableDropdownMenuItem(selected = value == current, text = { Text(display(value)) },
                    shapes = MenuDefaults.itemShape(index, choices.size),
                    selectedLeadingIcon = { Icon(Icons.Rounded.Check, null) },
                    onClick = {
                        expanded = false
                        select(value)
                    })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(
    label: String,
    day: Long?,
    error: String? = null,
    modifier: Modifier = Modifier,
    change: (Long) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val value = day?.let(::dateText) ?: "选择日期"
    val interaction = remember { MutableInteractionSource() }
    val labelPadding = with(LocalDensity.current) { MaterialTheme.typography.bodySmall.lineHeight.toDp() / 2 }
    Box(modifier.fillMaxWidth().clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button) { picking = true }
        .semantics { if (error != null) describeError(error) }
        .padding(top = labelPadding).heightIn(min = OutlinedTextFieldDefaults.MinHeight), propagateMinConstraints = true) {
        OutlinedTextFieldDefaults.DecorationBox(
            value = value, innerTextField = { Text(value, style = MaterialTheme.typography.bodyLarge) },
            enabled = true, singleLine = true, isError = error != null, visualTransformation = VisualTransformation.None,
            interactionSource = interaction, label = { Text(label) },
            trailingIcon = { Icon(Icons.Rounded.DateRange, null) },
            supportingText = error?.let { message -> { Text(message) } },
            container = { OutlinedTextFieldDefaults.Container(true, error != null, interaction, Modifier.fillMaxWidth()) },
        )
    }
    if (picking) {
        val initial = (day ?: LocalLedger.current.businessToday()).takeIf { it in editableServiceDates }
        val picker = rememberDatePickerState(initialSelectedDateMillis = initial?.times(MILLIS_PER_DAY), yearRange = editableYears)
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
    modifier: Modifier = Modifier,
    compactCurrency: Boolean = false,
    showConversion: Boolean = true,
) {
    val ledger = LocalLedger.current
    val main = ledger.fx.baseCurrency
    val code = currency.trim().uppercase(Locale.ROOT)
    val rate = ledger.rates[code]
    val choices = remember(main, ledger.rates) {
        (listOf(main) + ledger.rates.keys.sorted() + listOf("CNY", "USD", "HKD", "JPY", "EUR", "GBP")).distinct()
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val showCurrency = !compactCurrency || amount.isNotBlank()
        if (maxWidth >= 400.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(2f)) { TextField(label, amount, setAmount, KeyboardType.Decimal, error = error) }
                if (showCurrency) Box(Modifier.weight(1f)) { CurrencyField(currencyLabel, currency, choices, setCurrency) }
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(label, amount, setAmount, KeyboardType.Decimal, error = error)
            if (showCurrency) CurrencyField(currencyLabel, currency, choices, setCurrency)
        }
    }
    RevealSection(showConversion && code.isNotEmpty() && code != main) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TextField(conversionLabel ?: "折算金额（$main）", base, setBase, KeyboardType.Decimal)
            val hint = if (rate != null) {
                val exchangeRate = ledger.fx.display(rate.toBase.toBigDecimal())
                "1 $code = ${exchangeRate.stripTrailingZeros().toPlainString()} $main"
            } else baseHint
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CurrencyField(label: String, value: String, choices: List<String>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var matching by remember { mutableStateOf(false) }
    val suggestions = if (matching) choices.filter { it.contains(value.trim(), ignoreCase = true) } else choices
    val visible = expanded && suggestions.isNotEmpty()
    val focus = LocalFocusManager.current
    ExposedDropdownMenuBox(expanded = visible, onExpandedChange = {
        expanded = it
        matching = false
    }) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                change(it)
                matching = true
                expanded = true
            },
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(visible,
                    Modifier.menuAnchor(ExposedDropdownMenuAnchorType.SecondaryEditable))
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = {
                expanded = false
                focus.moveFocus(FocusDirection.Next)
            }),
        )
        ExposedDropdownMenu(visible, onDismissRequest = { expanded = false }) {
            suggestions.forEachIndexed { index, code ->
                SelectableDropdownMenuItem(
                    selected = code.equals(value.trim(), ignoreCase = true),
                    text = { Text(code) },
                    shapes = MenuDefaults.itemShape(index, suggestions.size),
                    selectedLeadingIcon = { Icon(Icons.Rounded.Check, null) },
                    onClick = {
                        change(code)
                        expanded = false
                    },
                )
            }
        }
    }
}

internal fun TextStyle.tabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
internal fun DetailLine(label: String, value: String, mergeDescendants: Boolean = true) {
    val contentColor = LocalContentColor.current
    val labelColor = if (contentColor == MaterialTheme.colorScheme.onSurface) MaterialTheme.colorScheme.onSurfaceVariant else contentColor
    BoxWithConstraints(Modifier.fillMaxWidth().semantics(mergeDescendants = mergeDescendants) {}) {
        if (maxWidth < 240.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = labelColor)
                Text(value, style = MaterialTheme.typography.bodyLarge.tabularNumbers())
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = labelColor)
            Text(value, Modifier.weight(1.45f), style = MaterialTheme.typography.bodyLarge.tabularNumbers(), textAlign = TextAlign.End)
        }
    }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirm: String,
    dismiss: () -> Unit,
    destructive: Boolean = false,
    dismissLabel: String = "取消",
    go: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            val colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors()
            TextButton(onClick = go, colors = colors) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(dismissLabel) } },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SaveButton(busy: Boolean, onClick: () -> Unit) {
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    TextButton(onClick = onClick, enabled = !busy, modifier = Modifier.padding(end = 4.dp).heightIn(min = 48.dp)
        .semantics { if (busy) stateDescription = "正在保存" }) {
        AnimatedContent(busy, transitionSpec = { fadeIn(effects) togetherWith fadeOut(effects) }, label = "保存状态") { saving ->
            if (saving) LoadingIndicator(Modifier.size(24.dp), color = LocalContentColor.current)
            else Icon(Icons.Rounded.Check, null)
        }
        Spacer(Modifier.width(8.dp))
        Text("保存")
    }
}

internal fun dateText(day: Long): String = LocalDate.ofEpochDay(day).toString()

internal fun servicePeriodText(start: Long, end: Long?): String =
    if (end == null) "${dateText(start)} 起长期有效" else "${dateText(start)} 至 ${dateText(end)}"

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
    value == null -> "—"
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

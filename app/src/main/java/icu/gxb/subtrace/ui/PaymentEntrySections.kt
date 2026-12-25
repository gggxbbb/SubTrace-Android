package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.CycleUnit

@Composable
internal fun PaymentAmountPanel(
    title: String?,
    amount: @Composable ColumnScope.() -> Unit,
    dates: @Composable ColumnScope.() -> Unit,
    details: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Section(title)
            ProvideTextStyle(MaterialTheme.typography.titleLarge) { amount() }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            dates()
            details()
        }
    }
}

@Composable
internal fun PaymentServiceDates(
    paidDay: Long?,
    start: Long?,
    end: Long?,
    lifetime: Boolean,
    termUnit: CycleUnit?,
    endError: String?,
    modifier: Modifier,
    choosePaidDay: (Long) -> Unit,
    chooseStart: (Long) -> Unit,
    chooseEnd: (Long?) -> Unit,
    chooseTerm: (CycleUnit) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (paidDay != null) DateField("付款日期", paidDay, change = choosePaidDay)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val startField: @Composable () -> Unit = {
                DateField(if (lifetime) "权益开始日期" else "服务开始日期", start, change = chooseStart)
            }
            val endField: @Composable () -> Unit = {
                if (lifetime) LifetimeEndField(end, endError, modifier, chooseEnd)
                else ServiceEndField(end, termUnit, endError, modifier,
                    chooseDate = chooseEnd, chooseUnit = chooseTerm)
            }
            if (maxWidth >= 480.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { startField() }
                    Column(Modifier.weight(1f)) { endField() }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    startField()
                    endField()
                }
            }
        }
    }
}

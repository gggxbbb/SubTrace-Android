package icu.gxb.subtrace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private const val week = "一二三四五六日"

@Composable
internal fun AgendaCalendar(
    today: Long, days: Map<Long, List<AgendaItem>>, selection: Long?, monthFilter: Long?, split: Boolean,
    browseMonth: (Long) -> Unit, select: (Long?) -> Unit,
) {
    val anchor = selection ?: monthFilter ?: today
    val month = LocalDate.ofEpochDay(anchor).withDayOfMonth(1)
    val startMonth = LocalDate.ofEpochDay(minOf(today - 7, days.keys.minOrNull() ?: today)).withDayOfMonth(1)
    val endMonth = LocalDate.ofEpochDay(maxOf(today + 30, days.keys.maxOrNull() ?: today)).withDayOfMonth(1)
    val first = month.toEpochDay()
    val last = month.plusMonths(1).toEpochDay() - 1
    var anchorDay by rememberSaveable(anchor, selection, monthFilter) { mutableLongStateOf(anchor) }
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("agenda-calendar")) {
        val cellWidth = maxOf(48.dp, 30.dp * scale)
        val fitsMonth = maxWidth >= cellWidth * 7
        var expanded by rememberSaveable(split, fitsMonth) { mutableStateOf(fitsMonth) }
        val capacity = ((maxWidth - 96.dp) / cellWidth).toInt().coerceIn(1, 7)
        val startDay = minOf(anchorDay, last - capacity + 1).coerceAtLeast(first)
        Column {
            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { browseMonth(month.minusMonths(1).toEpochDay()) }, enabled = month > startMonth) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "上个月")
                    }
                    TextButton(onClick = {
                        if (fitsMonth) expanded = !expanded
                        else browseMonth(first)
                    }) {
                        Text("${month.year} 年 ${month.monthValue} 月", style = MaterialTheme.typography.titleMedium)
                        if (fitsMonth) DisclosureArrow(expanded)
                    }
                    IconButton(onClick = { browseMonth(month.plusMonths(1).toEpochDay()) }, enabled = month < endMonth) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "下个月")
                    }
                }
                TextButton(onClick = {
                    anchorDay = today
                    select(today)
                }) {
                    Text("今天")
                }
            }
            val cell: @Composable (Long, Boolean, Modifier) -> Unit = { day, weekday, modifier ->
                DayCell(day, today, selection == day, days[day].orEmpty().size, weekday, modifier) {
                    select(day.takeUnless { it == selection })
                    if (expanded && !split) expanded = false
                }
            }
            if (expanded && fitsMonth) {
                val padding = month.dayOfWeek.value - 1
                Column {
                    Row(Modifier.fillMaxWidth()) {
                        for (day in week) Box(Modifier.weight(1f).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                            Text(day.toString(), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    for (row in 0 until (padding + month.lengthOfMonth() + 6) / 7) {
                        Row(Modifier.fillMaxWidth()) {
                            for (column in 0..6) {
                                val offset = row * 7 + column - padding
                                if (offset in 0 until month.lengthOfMonth()) cell(first + offset, false, Modifier.weight(1f))
                                else Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { anchorDay = maxOf(first, startDay - capacity) }, enabled = startDay > first) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "上一页日期")
                    }
                    repeat(capacity) { cell(startDay + it, true, Modifier.weight(1f)) }
                    IconButton(onClick = { anchorDay = startDay + capacity }, enabled = startDay + capacity <= last) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "下一页日期")
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(day: Long, today: Long, active: Boolean, count: Int, weekday: Boolean, modifier: Modifier,
                    choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val date = LocalDate.ofEpochDay(day)
    val color = when {
        active -> colors.primary
        day == today -> colors.secondaryContainer
        else -> Color.Transparent
    }
    Surface(onClick = choose, shape = MaterialTheme.shapes.large, color = color,
        contentColor = when {
            active -> colors.onPrimary
            day == today -> colors.onSecondaryContainer
            else -> colors.onSurface
        },
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "${dateText(day)}，$count 项日程"
            selected = active
            this.onClick(label = "筛选日期") { choose(); true }
        }) {
        Column(Modifier.heightIn(min = if (weekday) 68.dp else 48.dp).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (weekday) Text(week[date.dayOfWeek.value - 1].toString(), style = MaterialTheme.typography.labelMedium)
            Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium.tabularNumbers())
            val dot = if (count == 0) Color.Transparent else if (active) LocalContentColor.current else colors.primary
            Box(Modifier.size(5.dp).background(dot, CircleShape))
        }
    }
}

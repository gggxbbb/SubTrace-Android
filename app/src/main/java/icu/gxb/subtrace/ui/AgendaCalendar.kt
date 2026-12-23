package icu.gxb.subtrace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private const val week = "一二三四五六日"

@Composable
internal fun AgendaCalendar(
    today: Long, days: Map<Long, List<AgendaItem>>, selection: Long?, split: Boolean, select: (Long?) -> Unit,
) {
    var expanded by rememberSaveable(split) { mutableStateOf(split) }
    var anchor by rememberSaveable(today) { mutableLongStateOf(today) }
    val month = LocalDate.ofEpochDay(anchor).withDayOfMonth(1)
    val startMonth = LocalDate.ofEpochDay(minOf(today - 7, days.keys.firstOrNull() ?: today)).withDayOfMonth(1)
    val endMonth = LocalDate.ofEpochDay(maxOf(today + 30, days.keys.lastOrNull() ?: today)).withDayOfMonth(1)
    val first = startMonth.toEpochDay()
    val last = endMonth.plusMonths(1).toEpochDay() - 1
    val strip = rememberLazyListState(initialFirstVisibleItemIndex = (today - first).toInt())
    val visibleMonth by remember(strip, first) {
        derivedStateOf { LocalDate.ofEpochDay(first + strip.firstVisibleItemIndex).withDayOfMonth(1) }
    }
    val shown = if (expanded) month else visibleMonth
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                if (!expanded) anchor = shown.toEpochDay()
                else if (month != visibleMonth) strip.requestScrollToItem((month.toEpochDay() - first).toInt())
                expanded = !expanded
            }) {
                Text("${shown.year} 年 ${shown.monthValue} 月", style = MaterialTheme.typography.titleMedium)
                DisclosureArrow(expanded)
            }
            Spacer(Modifier.weight(1f))
            if (expanded) {
                IconButton(onClick = { anchor = month.minusMonths(1).toEpochDay() }, enabled = month > startMonth) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "上个月")
                }
                IconButton(onClick = { anchor = month.plusMonths(1).toEpochDay() }, enabled = month < endMonth) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "下个月")
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxOf(maxWidth / 7, 48.dp, 30.dp * scale)
            val cell: @Composable (Long, Boolean) -> Unit = { day, weekday ->
                DayCell(day, today, selection == day, days[day].orEmpty().size, weekday, Modifier.width(width)) {
                    select(day.takeUnless { it == selection })
                    if (expanded && !split) {
                        strip.requestScrollToItem((day - first).toInt())
                        expanded = false
                    }
                }
            }
            if (expanded) {
                val padding = month.dayOfWeek.value - 1
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    Row {
                        for (day in week) Box(Modifier.width(width).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                            Text(day.toString(), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    for (row in 0 until (padding + month.lengthOfMonth() + 6) / 7) {
                        Row {
                            for (column in 0..6) {
                                val offset = row * 7 + column - padding
                                if (offset in 0 until month.lengthOfMonth()) cell(month.toEpochDay() + offset, false)
                                else Spacer(Modifier.width(width))
                            }
                        }
                    }
                }
            } else {
                LazyRow(state = strip) {
                    items((last - first + 1).toInt(), key = { first + it }) { cell(first + it, true) }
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

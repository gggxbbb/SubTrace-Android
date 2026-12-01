package icu.gxb.subtrace.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.platform.LinkedAppAvatar
import java.math.BigDecimal
import java.text.Collator
import java.util.Locale

internal enum class SubscriptionFilter(val label: String) {
    ALL("全部"), ACTIVE("进行中"), DUE("临期"), EXPIRED("已到期"), UNKNOWN("待补金额"),
    CANCELLED("已取消"), ARCHIVED("已归档"),
}

internal enum class SubscriptionSort(val label: String) {
    EXPIRY("到期日"), NAME("名称"), DAILY("日均成本"), MONTHLY("月均成本"),
}

internal data class SubscriptionRow(
    val subscription: Subscription,
    val expiry: Long?,
    val daily: BigDecimal?,
    val unknownPayments: Int,
) {
    val monthly: BigDecimal? get() = daily?.multiply(BigDecimal("30.4"))

    fun matches(filter: SubscriptionFilter, today: Long): Boolean = when (filter) {
        SubscriptionFilter.ALL -> subscription.status != SubscriptionStatus.ARCHIVED
        SubscriptionFilter.ACTIVE -> subscription.status == SubscriptionStatus.ACTIVE && (expiry == null || expiry > today)
        SubscriptionFilter.DUE -> subscription.status == SubscriptionStatus.ACTIVE && expiry != null && expiry in today..today + 14
        SubscriptionFilter.EXPIRED -> subscription.status == SubscriptionStatus.ACTIVE && expiry != null && expiry <= today
        SubscriptionFilter.UNKNOWN -> subscription.status != SubscriptionStatus.ARCHIVED && unknownPayments > 0
        SubscriptionFilter.CANCELLED -> subscription.status == SubscriptionStatus.CANCELLED
        SubscriptionFilter.ARCHIVED -> subscription.status == SubscriptionStatus.ARCHIVED
    }
}

internal fun subscriptionOrder(sort: SubscriptionSort, ascending: Boolean): Comparator<SubscriptionRow> {
    val names = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    fun <T : Comparable<T>> compareAmounts(left: T?, right: T?): Int = when {
        left == null -> if (right == null) 0 else 1
        right == null -> -1
        ascending -> left.compareTo(right)
        else -> right.compareTo(left)
    }
    return Comparator<SubscriptionRow> { left, right ->
        when (sort) {
            SubscriptionSort.EXPIRY -> compareAmounts(left.expiry, right.expiry)
            SubscriptionSort.NAME -> if (ascending) names.compare(left.subscription.name, right.subscription.name)
                else names.compare(right.subscription.name, left.subscription.name)
            SubscriptionSort.DAILY -> compareAmounts(left.daily, right.daily)
            SubscriptionSort.MONTHLY -> compareAmounts(left.monthly, right.monthly)
        }
    }.thenBy(names) { it.subscription.name }.thenBy { it.subscription.id }
}

@Composable
internal fun SubscriptionList(state: LedgerState, today: Long, open: (String) -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("subscription-list", Context.MODE_PRIVATE) }
    var cards by remember { mutableStateOf(preferences.getBoolean("cards", false)) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SubscriptionFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(SubscriptionSort.EXPIRY) }
    var ascending by rememberSaveable { mutableStateOf(true) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val rows = remember(state, today) {
        val payments = state.payments.values.groupBy(Payment::subscriptionId)
        state.subscriptions.values.map { subscription ->
            val records = payments[subscription.id].orEmpty()
            val daily = if (Billing.costUnknownOn(subscription, records, today)) null else Billing.costOn(subscription, records, today)
            SubscriptionRow(subscription, Billing.expiry(subscription, records, today), daily,
                records.count { it.amount == null && it.source != PaymentSource.BUNDLE })
        }
    }
    val categories = remember(rows) { rows.map { it.subscription.category }.filter(String::isNotBlank).distinct().sorted() }
    val dueCount = rows.count { it.matches(SubscriptionFilter.DUE, today) }
    val unknownCount = rows.filter { it.matches(SubscriptionFilter.UNKNOWN, today) }.sumOf(SubscriptionRow::unknownPayments)
    val filtered = remember(rows, category, query, filter, sort, ascending, today) {
        rows.filter {
            it.matches(filter, today) && (category.isEmpty() || it.subscription.category == category) &&
                (it.subscription.name.contains(query.trim(), true) || it.subscription.category.contains(query.trim(), true))
        }.sortedWith(subscriptionOrder(sort, ascending))
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag("subscription-directory"), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { LedgerOverview(state, today, open) }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(filter == SubscriptionFilter.DUE, {
                    filter = if (filter == SubscriptionFilter.DUE) SubscriptionFilter.ALL else SubscriptionFilter.DUE
                    query = ""; category = ""
                }, label = { Text("14 天内到期 $dueCount") })
                FilterChip(filter == SubscriptionFilter.UNKNOWN, {
                    filter = if (filter == SubscriptionFilter.UNKNOWN) SubscriptionFilter.ALL else SubscriptionFilter.UNKNOWN
                    query = ""; category = ""
                }, label = { Text("待补金额 $unknownCount 笔") })
            }
        }
        item { TextField("搜索订阅", query, { query = it }) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                FilterChip(showFilters, { showFilters = !showFilters }, label = { Text("筛选与排序") })
                TextButton(onClick = {
                    cards = !cards
                    preferences.edit().putBoolean("cards", cards).apply()
                }) { Text(if (cards) "切换为清单" else "切换为卡片") }
            }
        }
        if (showFilters) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectField("状态", filter, SubscriptionFilter.entries, SubscriptionFilter::label) { filter = it }
                if (categories.isNotEmpty()) {
                    SelectField("分类", category, listOf("") + categories, { it.ifEmpty { "全部" } }) { category = it }
                }
                SelectField("排序字段", sort, SubscriptionSort.entries, SubscriptionSort::label) { sort = it }
                SelectField("顺序", ascending, listOf(true, false), { if (it) "升序" else "降序" }) { ascending = it }
            }
        }
        if (filtered.isEmpty()) item {
            Text(if (rows.isEmpty()) "暂无订阅" else "没有符合条件的订阅", Modifier.padding(vertical = 12.dp))
            if (rows.isNotEmpty()) TextButton(onClick = { category = ""; query = ""; filter = SubscriptionFilter.ALL }) {
                Text("清除筛选")
            }
        }
        items(filtered, key = { it.subscription.id }) { row ->
            val subscription = row.subscription
            val status = when {
                subscription.status == SubscriptionStatus.CANCELLED -> "已取消"
                subscription.status == SubscriptionStatus.ARCHIVED -> "已归档"
                row.expiry == null -> "待登记到期日"
                row.expiry < today -> "已到期 · ${dateText(row.expiry)}"
                row.expiry == today -> "今天到期"
                else -> "${dateText(row.expiry)} 到期"
            }
            val summary = listOfNotNull(subscription.category.takeIf(String::isNotBlank), status,
                "待补金额".takeIf { row.unknownPayments > 0 }).joinToString(" · ")
            val daily = row.daily?.let { displayAmount(state.fx.display(it), state.fx.baseCurrency) } ?: "金额未知"
            val monthly = row.monthly?.let { displayAmount(state.fx.display(it), state.fx.baseCurrency) } ?: "金额未知"
            if (cards) {
                ElevatedCard(onClick = { open(subscription.id) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LinkedAppAvatar(subscription.linkedPackage, fallbackText = subscription.name)
                            Text(subscription.name, style = MaterialTheme.typography.titleMedium)
                        }
                        Text(summary, style = MaterialTheme.typography.bodyMedium)
                        Text("日均 $daily · 月均 $monthly", style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else {
                ListItem(
                    modifier = Modifier.clickable { open(subscription.id) },
                    headlineContent = { Text(subscription.name) },
                    supportingContent = { Text(summary) },
                    leadingContent = { LinkedAppAvatar(subscription.linkedPackage, fallbackText = subscription.name) },
                    trailingContent = { Text(if (sort == SubscriptionSort.MONTHLY) "月均 $monthly" else "日均 $daily") },
                )
                HorizontalDivider()
            }
        }
    }
}

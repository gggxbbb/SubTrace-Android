package icu.gxb.subtrace.ui

import android.content.Context
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.nonInteractiveScrollbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.data.eventlog.compiledOverview
import icu.gxb.subtrace.data.eventlog.presentationPreferences
import icu.gxb.subtrace.domain.DirectoryPreferences
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Overview
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.includedInReports
import icu.gxb.subtrace.platform.SubscriptionAvatar
import java.math.BigDecimal
import java.text.Collator
import java.util.Locale

internal enum class SubscriptionFilter(val label: String) {
    ALL("全部"), ACTIVE("今日有效"), DUE("临期"), EXPIRED("已到期"),
    // Android 还原 0.4.0 的 Activity 状态时会按原名读取这个枚举值。
    UNKNOWN("全部"), CANCELLED("已取消"), ARCHIVED("已归档");

    val current: SubscriptionFilter get() = if (this == UNKNOWN) ALL else this

    companion object {
        val options = entries - UNKNOWN
    }
}

internal enum class SubscriptionSort(val label: String) {
    ATTENTION("近期需关注"), EXPIRY("到期日"), NAME("名称"), DAILY("今日摊销"), MONTHLY("本月摊销"),
}

private const val ARCHIVED_MONTHLY_LABEL = "本月未计入报表"

internal data class SubscriptionRow(
    val subscription: Subscription,
    val expiry: Long?,
    val daily: BigDecimal?,
    val monthly: BigDecimal?,
    val activeToday: Boolean,
    val estimatedDay: Long? = null,
    val lifetime: Payment? = null,
    val dailyUnknown: Boolean = false,
    val monthlyUnknown: Boolean = false,
    val nextStartDay: Long? = null,
    val plan: String? = null,
) {
    val attentionDay: Long? get() = nextStartDay?.takeIf { !activeToday } ?: estimatedDay ?: expiry

    fun matches(filter: SubscriptionFilter, today: Long): Boolean = when (filter) {
        SubscriptionFilter.ALL, SubscriptionFilter.UNKNOWN -> subscription.status != SubscriptionStatus.ARCHIVED
        SubscriptionFilter.ACTIVE -> activeToday
        SubscriptionFilter.DUE -> subscription.status == SubscriptionStatus.ACTIVE && expiry != null && expiry in (today + 1)..(today + 14)
        SubscriptionFilter.EXPIRED -> subscription.status == SubscriptionStatus.ACTIVE && nextStartDay == null &&
            (expiry?.let { it <= today } == true || lifetime?.endDay?.let { it <= today } == true)
        SubscriptionFilter.CANCELLED -> subscription.status == SubscriptionStatus.CANCELLED
        SubscriptionFilter.ARCHIVED -> subscription.status == SubscriptionStatus.ARCHIVED
    }
}

internal data class DirectoryContent(val overview: Overview, val rows: List<SubscriptionRow>)

private enum class AttentionGroup { UPCOMING, RECENTLY_DUE, LATER, UNSCHEDULED, PAST, CANCELLED, ARCHIVED }

private fun SubscriptionRow.attentionGroup(today: Long): AttentionGroup {
    val day = attentionDay
    return when {
        subscription.status == SubscriptionStatus.ARCHIVED -> AttentionGroup.ARCHIVED
        subscription.status == SubscriptionStatus.CANCELLED -> AttentionGroup.CANCELLED
        lifetime?.endDay?.let { it <= today } == true -> AttentionGroup.PAST
        day == null -> AttentionGroup.UNSCHEDULED
        day in today..(today + 14) -> AttentionGroup.UPCOMING
        day in (today - 14) until today -> AttentionGroup.RECENTLY_DUE
        day > today -> AttentionGroup.LATER
        else -> AttentionGroup.PAST
    }
}

internal fun directoryContent(compiled: CompiledLedger, today: Long): DirectoryContent {
    val state = ScreenLedgerProjection(compiled, today).state()
    val queries = LedgerQueries(compiled)
    val overview = compiledOverview(compiled, state, today, queries)
    val monthly = overview.month.items.groupBy { it.id }
    val timelinesBySubscription = compiled.entitlements.values.groupBy { it.subscription }
    val paymentsBySubscription = state.payments.values.groupBy(Payment::subscriptionId)
    val rows = state.subscriptions.values.map { subscription ->
        val id = LedgerId(subscription.id)
        val daily = if (subscription.includedInReports) queries.costOn(id, today) else null
        val expiry = queries.coverageEnd(id, today)
        val renewal = queries.renewalDate(id, today)
        val timelines = timelinesBySubscription[id].orEmpty()
        val latest = timelines.filter { it.definition.start <= today }.maxWithOrNull(compareBy({ it.definition.start }, { it.lifetime }, { it.id.value }))
        val lifetime = latest?.takeIf { it.lifetime }
            ?: timelines.filter { it.lifetime && it.definition.start > today }.minByOrNull { it.definition.start }?.takeIf { expiry == null && renewal == null }
        val record = lifetime?.let { state.payments.getValue(it.id.value).copy(endDay = it.actualEnd) }
        val month = monthly[subscription.id]
        val payments = paymentsBySubscription[subscription.id].orEmpty()
        SubscriptionRow(subscription, expiry, daily?.known, month?.sumOf { it.cost }, subscription.id in overview.activeIds,
            renewal.takeIf { expiry == null && queries.renewalEnabled(id, today) }, record,
            daily?.complete == false, month?.any { it.unknownCount > 0 } == true,
            queries.nextServiceStart(id, today).takeIf { subscription.id !in overview.activeIds },
            Billing.currentPlan(subscription, payments, today).takeUnless { it == subscription.name })
    }
    return DirectoryContent(overview, rows)
}

internal fun subscriptionOrder(sort: SubscriptionSort, ascending: Boolean, today: Long): Comparator<SubscriptionRow> {
    val names = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    fun <T : Comparable<T>> compareAmounts(left: T?, right: T?): Int = when {
        left == null -> if (right == null) 0 else 1
        right == null -> -1
        ascending -> left.compareTo(right)
        else -> right.compareTo(left)
    }
    return Comparator<SubscriptionRow> { left, right ->
        when (sort) {
            SubscriptionSort.ATTENTION -> {
                val group = left.attentionGroup(today)
                val groups = group.compareTo(right.attentionGroup(today))
                if (groups != 0) groups else if (group == AttentionGroup.RECENTLY_DUE || group == AttentionGroup.PAST) {
                    compareValues(right.attentionDay, left.attentionDay)
                } else compareAmounts(left.attentionDay, right.attentionDay)
            }
            SubscriptionSort.EXPIRY -> compareAmounts(left.expiry, right.expiry)
            SubscriptionSort.NAME -> if (ascending) names.compare(left.subscription.name, right.subscription.name)
                else names.compare(right.subscription.name, left.subscription.name)
            SubscriptionSort.DAILY -> compareAmounts(left.daily.takeUnless { left.dailyUnknown }, right.daily.takeUnless { right.dailyUnknown })
            SubscriptionSort.MONTHLY -> compareAmounts(left.monthly.takeUnless { left.monthlyUnknown }, right.monthly.takeUnless { right.monthlyUnknown })
        }
    }.thenBy(names) { it.subscription.name }.thenBy { it.subscription.id }
}

@Composable
internal fun LibraryPane(page: Page, onSelect: (Page) -> Unit, content: @Composable () -> Unit) {
    val pages = listOf(Page.SUBSCRIPTIONS, Page.BUNDLES)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PrimaryTabRow(selectedTabIndex = pages.indexOf(page), modifier = Modifier.widthIn(max = 840.dp)) {
            pages.forEach { target ->
                Tab(selected = page == target, onClick = { onSelect(target) },
                    text = { Text(if (target == Page.SUBSCRIPTIONS) "全部订阅" else target.title) })
            }
        }
        content()
    }
}

@Composable
internal fun SubscriptionList(
    compiled: CompiledLedger, today: Long, selectedId: String? = null,
    pages: LedgerPageCache = remember { LedgerPageCache() },
    welcome: @Composable () -> Unit = { EmptyPage("暂无订阅", Icons.Rounded.DateRange) },
    compactOverview: Boolean = false,
    onPreferencesChanged: (DirectoryPreferences) -> Unit = {},
    open: (String) -> Unit,
) {
    val persisted = remember(compiled.settings) { presentationPreferences(compiled.settings).directory }
    LaunchedEffect(pages, compiled, today) {
        pages.directory.refresh(compiled to today) { directoryContent(compiled, today) }
        pages.warmCurrentMonth(compiled, today)
    }
    val directory = pages.directory.current ?: return LoadingLedger()
    if (directory.rows.isEmpty()) {
        Box(Modifier.fillMaxSize().testTag("subscription-directory")) { welcome() }
        return
    }
    DirectoryView(directory, today, selectedId, persisted, compactOverview, onPreferencesChanged, open)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DirectoryView(
    directory: DirectoryContent, today: Long, selectedId: String?, persisted: DirectoryPreferences,
    compactOverview: Boolean, onPreferencesChanged: (DirectoryPreferences) -> Unit,
    open: (String) -> Unit,
) {
    var cards by rememberSaveable(persisted.cards) { mutableStateOf(persisted.cards) }
    var query by rememberSaveable { mutableStateOf("") }
    var categoryId by rememberSaveable(persisted.categoryId) { mutableStateOf(persisted.categoryId) }
    var savedFilter by rememberSaveable(persisted.filter) { mutableStateOf(SubscriptionFilter.valueOf(persisted.filter)) }
    var beforeDue by rememberSaveable { mutableStateOf(SubscriptionFilter.ALL.name) }
    var sort by rememberSaveable(persisted.sort) { mutableStateOf(SubscriptionSort.valueOf(persisted.sort)) }
    var ascending by rememberSaveable(persisted.ascending) { mutableStateOf(persisted.ascending) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val filter = savedFilter.current
    if (savedFilter != filter) SideEffect { savedFilter = filter }
    fun preferencesChanged() = onPreferencesChanged(DirectoryPreferences(cards, savedFilter.current.name, categoryId, sort.name, ascending))
    val rows = directory.rows
    val categories = remember(rows) {
        buildMap {
            if (rows.any { it.subscription.categoryId == null }) put(UNCATEGORIZED, "未分类")
            putAll(rows.mapNotNull { row -> row.subscription.categoryId?.let { it to row.subscription.category } }
                .distinctBy { it.first }.sortedBy { it.second })
        }
    }
    val category = categories[categoryId].orEmpty()
    val matches = remember(rows, categoryId, category, query) {
        val keyword = query.trim()
        rows.filter { row ->
            val item = row.subscription
            (category.isEmpty() || (item.categoryId ?: UNCATEGORIZED) == categoryId) &&
                (keyword.isEmpty() || (listOfNotNull(item.name, row.plan, item.category, item.merchant, item.account) + item.aliases)
                    .any { it.contains(keyword, ignoreCase = true) })
        }
    }
    val dueCount = remember(matches, today) { matches.count { it.matches(SubscriptionFilter.DUE, today) } }
    val filtered = remember(matches, filter, sort, ascending, today) {
        matches.filter { it.matches(filter, today) }.sortedWith(subscriptionOrder(sort, ascending, today))
    }
    val fontScale = LocalDensity.current.fontScale
    val focus = LocalFocusManager.current
    fun selectSubscription(id: String) {
        focus.clearFocus()
        open(id)
    }
    val grid = rememberLazyGridState()
    val motion = MaterialTheme.motionScheme
    val scrollbar = grid.scrollIndicatorState?.let { Modifier.nonInteractiveScrollbar(it, Orientation.Vertical) } ?: Modifier
    val advancedState = filter != SubscriptionFilter.ALL && filter != SubscriptionFilter.DUE
    val customSort = sort != SubscriptionSort.ATTENTION
    val filtering = advancedState || category.isNotEmpty() || customSort
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
      val stacked = maxWidth < 380.dp * fontScale.coerceAtLeast(1f)
      LazyVerticalGrid(
        columns = if (cards) GridCells.Adaptive(248.dp * fontScale.coerceAtLeast(1f)) else GridCells.Fixed(1),
        state = grid,
        modifier = Modifier.widthIn(max = 840.dp).fillMaxSize().then(scrollbar).testTag("subscription-directory"),
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 104.dp + LocalLedgerBottomInset.current),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(if (cards) 8.dp else 2.dp),
      ) {
        item(key = "tools", span = { GridItemSpan(maxLineSpan) }) {
          Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LedgerSearchField(query, { query = it }, "搜索订阅", Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        focus.clearFocus()
                        showFilters = true
                    }) {
                        Box {
                            Icon(painterResource(R.drawable.ic_filter_list), "筛选与排序")
                            if (filtering) Badge(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp))
                        }
                    }
                    IconToggleButton(checked = cards, onCheckedChange = {
                        cards = it
                        preferencesChanged()
                    }) {
                        if (cards) Icon(Icons.AutoMirrored.Rounded.List, "切换为清单")
                        else Icon(painterResource(R.drawable.ic_grid_view), "切换为卡片")
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (dueCount > 0 || filter == SubscriptionFilter.DUE || query.isNotBlank() || category.isNotEmpty()) {
                    FilterChip(filter == SubscriptionFilter.DUE, {
                        focus.clearFocus()
                        if (filter == SubscriptionFilter.DUE) savedFilter = SubscriptionFilter.valueOf(beforeDue).current
                        else {
                            beforeDue = filter.name
                            savedFilter = SubscriptionFilter.DUE
                        }
                        preferencesChanged()
                    }, label = { Text("14 天内到期 $dueCount") })
                }
                if (advancedState) ActiveFilterChip("状态 · ${filter.label}") { savedFilter = SubscriptionFilter.ALL; preferencesChanged() }
                if (category.isNotEmpty()) ActiveFilterChip("分类 · $category") { categoryId = ""; preferencesChanged() }
                if (customSort) {
                    val direction = if (ascending) "升序" else "降序"
                    ActiveFilterChip("排序 · ${sort.label} $direction") {
                        sort = SubscriptionSort.ATTENTION
                        ascending = true
                        preferencesChanged()
                    }
                }
            }
          }
        }
        if (filtered.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (query.isBlank() && category.isEmpty() && filter == SubscriptionFilter.ALL) {
                    Text("全部订阅均已归档", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = {
                        savedFilter = SubscriptionFilter.ARCHIVED
                        preferencesChanged()
                    }) { Text("查看已归档") }
                } else {
                    Text("没有符合条件的订阅", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = {
                        focus.clearFocus()
                        categoryId = ""
                        query = ""
                        savedFilter = SubscriptionFilter.ALL
                        preferencesChanged()
                    }) { Text("清除筛选") }
                }
            }
        }
        itemsIndexed(filtered, key = { _, row -> row.subscription.id }) { index, row ->
            val subscription = row.subscription
            val active = subscription.id == selectedId
            val summary = subscriptionRowSummary(row, today, selected = active, separateDate = stacked || cards)
            val daily = row.daily?.let { reportAmountText(it, directory.overview.currency, row.dailyUnknown) }
            val monthly = row.monthly?.let { reportAmountText(it, directory.overview.currency, row.monthlyUnknown) }
            val excluded = !subscription.includedInReports
            val showMonthly = sort == SubscriptionSort.MONTHLY
            val amount = if (showMonthly) monthly else daily
            val animation = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
                .testTag("subscription-row")
            if (cards) Surface(
                    onClick = { selectSubscription(subscription.id) },
                    modifier = animation.fillMaxWidth().semantics { if (selectedId != null) selected = active },
                    shape = MaterialTheme.shapes.large,
                    color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(Modifier.padding(if (compactOverview) 12.dp else 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SubscriptionAvatar(subscription, size = if (compactOverview) 32.dp else 48.dp)
                            if (compactOverview) {
                                Text(subscription.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (daily != null && !stacked) Column(Modifier.widthIn(max = 120.dp * fontScale.coerceAtLeast(1f)), horizontalAlignment = Alignment.End) {
                                    Text(daily, style = MaterialTheme.typography.labelLarge.tabularNumbers())
                                    Text("今日摊销", style = MaterialTheme.typography.labelSmall)
                                }
                            } else Box(Modifier.weight(1f))
                            if (active) Icon(Icons.Rounded.Check, null)
                        }
                        if (!compactOverview) Text(subscription.name, style = MaterialTheme.typography.titleLarge, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        Text(summary, style = MaterialTheme.typography.bodyMedium)
                        val costs = listOfNotNull(daily?.takeUnless { compactOverview && !stacked }?.let { "今日摊销 $it" },
                            if (excluded) ARCHIVED_MONTHLY_LABEL else monthly?.let { "本月摊销 $it" })
                        if (costs.isNotEmpty()) Text(costs.joinToString(" · "), style = MaterialTheme.typography.labelLarge.tabularNumbers())
                    }
                } else if (stacked) SegmentedListItem(
                    selected = active, onClick = { selectSubscription(subscription.id) },
                    modifier = animation,
                    shapes = ListItemDefaults.segmentedShapes(index, filtered.size),
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(summary, style = MaterialTheme.typography.bodyMedium)
                            if (showMonthly && excluded) Text(ARCHIVED_MONTHLY_LABEL)
                            else if (amount != null) Text((if (showMonthly) "本月摊销 " else "今日摊销 ") + amount,
                                style = MaterialTheme.typography.labelLarge.tabularNumbers())
                        }
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SubscriptionAvatar(subscription, size = 36.dp)
                        Text(subscription.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (active) Icon(Icons.Rounded.Check, null)
                    }
                } else SegmentedListItem(
                    selected = active, onClick = { selectSubscription(subscription.id) },
                    modifier = animation,
                    shapes = ListItemDefaults.segmentedShapes(index, filtered.size),
                    leadingContent = {
                        Box {
                            SubscriptionAvatar(subscription, size = if (compactOverview) 36.dp else 44.dp)
                            if (active) Badge(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp), containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary) {
                                Icon(Icons.Rounded.Check, null, Modifier.size(12.dp))
                            }
                        }
                    },
                    trailingContent = {
                        Column(Modifier.widthIn(max = 120.dp * fontScale.coerceAtLeast(1f)).width(IntrinsicSize.Max)) {
                            if (amount != null) {
                                Text(if (showMonthly) "本月摊销" else "今日摊销",
                                    Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End)
                            }
                            val trailing = if (showMonthly && excluded) ARCHIVED_MONTHLY_LABEL else amount
                            if (trailing != null) Text(
                                trailing,
                                Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.titleMedium.tabularNumbers(), textAlign = TextAlign.End,
                            )
                        }
                    },
                    supportingContent = { Text(summary, style = MaterialTheme.typography.bodyMedium) },
                ) { Text(subscription.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
      }
    }
    if (showFilters) LedgerSheet(onDismiss = { showFilters = false }) { close ->
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("筛选与排序", style = MaterialTheme.typography.headlineSmall)
            SelectField("状态", filter, SubscriptionFilter.options, SubscriptionFilter::label) {
                if (it == SubscriptionFilter.DUE && filter != it) beforeDue = filter.name
                savedFilter = it
                preferencesChanged()
            }
            if (categories.isNotEmpty()) SelectField("分类", categoryId.takeIf { it in categories }.orEmpty(), listOf("") + categories.keys,
                { categories[it] ?: "全部" }) { categoryId = it; preferencesChanged() }
            Section("排序")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in SubscriptionSort.entries) {
                    FilterChip(selected = sort == option, onClick = {
                        sort = option
                        if (option == SubscriptionSort.ATTENTION) ascending = true
                        preferencesChanged()
                    }, label = { Text(option.label) })
                }
            }
            if (customSort) ConnectedChoices(listOf(true, false), ascending, { if (it) "升序" else "降序" }) { ascending = it; preferencesChanged() }
            Button(onClick = { close { showFilters = false } }, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) { Text("完成") }
        }
    }
}

@Composable
private fun ActiveFilterChip(label: String, clear: () -> Unit) {
    InputChip(selected = true, onClick = clear, label = { Text(label) },
        trailingIcon = { Icon(Icons.Rounded.Close, "移除筛选条件", Modifier.size(18.dp)) })
}

@Composable
private fun subscriptionRowSummary(row: SubscriptionRow, today: Long, selected: Boolean, separateDate: Boolean): androidx.compose.ui.text.AnnotatedString {
    val colors = MaterialTheme.colorScheme
    val expiry = row.expiry
    val near = row.matches(SubscriptionFilter.DUE, today)
    val expired = row.matches(SubscriptionFilter.EXPIRED, today)
    val status = when {
        row.subscription.status == SubscriptionStatus.CANCELLED -> "已取消"
        row.subscription.status == SubscriptionStatus.ARCHIVED -> "已归档"
        row.lifetime?.endDay?.let { it <= today } == true -> "终身权益已结束 · ${dateText(requireNotNull(row.lifetime.endDay))}"
        row.lifetime?.startDay?.let { it > today } == true -> "终身权益 · ${dateText(row.lifetime.startDay)} 生效"
        row.lifetime != null -> "终身权益"
        row.nextStartDay != null -> "已预购 · ${dateText(row.nextStartDay)} 开始"
        row.estimatedDay != null -> "预计续费 · ${dateText(row.estimatedDay)}"
        expiry == null -> "待登记到期日"
        expiry < today -> "已到期 · ${dateText(expiry)}"
        expiry == today -> "今天已到期"
        near -> "${expiry - today} 天后到期 · ${dateText(expiry)}"
        else -> "${dateText(expiry)} 到期"
    }
    return buildAnnotatedString {
        val labels = listOfNotNull(row.plan, row.subscription.category.takeIf(String::isNotBlank))
        if (labels.isNotEmpty()) {
            append(labels.joinToString(" · "))
            append(if (separateDate) "\n" else " · ")
        }
        when {
            !selected && expired -> withStyle(SpanStyle(color = colors.error)) { append(status) }
            !selected && near -> withStyle(SpanStyle(color = colors.tertiary)) { append(status) }
            else -> append(status)
        }
    }
}

package icu.gxb.subtrace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Composable
internal fun BundleList(state: LedgerState, selectedId: String? = null, open: (String) -> Unit) {
    if (state.bundles.isEmpty()) return EmptyPage("暂无联合会员", ImageVector.vectorResource(R.drawable.ic_layers))
    val ordered = remember(state.bundles) {
        state.bundles.values.sortedWith(compareByDescending(Bundle::paidDay).thenBy(Bundle::name))
    }
    val members = remember(state.payments) { state.payments.values.groupBy(Payment::bundleId) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val side = if (maxWidth >= 600.dp) 24.dp else 16.dp
        LazyVerticalGrid(
            columns = GridCells.Adaptive(280.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)),
            modifier = Modifier.widthIn(max = 1140.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = side, top = 12.dp, end = side, bottom = 100.dp),
        ) {
            for (archived in listOf(false, true)) {
                val group = ordered.filter { it.archived == archived }
                if (archived && group.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Section("已归档") }
                items(group, key = Bundle::id) { bundle ->
                    val subscriptions = members[bundle.id].orEmpty().map { state.subscriptions.getValue(it.subscriptionId) }
                    BundleListItem(bundle, subscriptions.sortedBy(Subscription::name), selectedId?.let { it == bundle.id }, open)
                }
            }
        }
    }
}

@Composable
private fun BundleListItem(bundle: Bundle, members: List<Subscription>, selected: Boolean?, open: (String) -> Unit) {
    Card(onClick = { open(bundle.id) },
        modifier = Modifier.fillMaxWidth().semantics { if (selected != null) this.selected = selected },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = if (selected == true) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(bundle.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
                if (selected == true) Icon(Icons.Default.Check, null)
            }
            Text(moneyText(bundle.total), style = MaterialTheme.typography.titleMedium)
            Text("${dateText(bundle.startDay)} 至 ${dateText(bundle.endDay)}",
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected == true) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                for (member in members.take(3)) SubscriptionAvatar(member, size = 28.dp)
                Text("${members.size} 项订阅", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun BundleDetail(
    state: LedgerState,
    id: String,
    actions: LedgerActions,
    navigate: (Screen) -> Unit,
    back: () -> Unit,
    history: (RecordKind, String) -> Unit,
) {
    val bundle = state.bundles[id] ?: return EmptyPage("找不到联合会员")
    val payments = state.payments.values.filter { it.bundleId == id }.sortedBy { state.subscriptions[it.subscriptionId]?.name }
    var confirmingDeletion by rememberSaveable(id) { mutableStateOf(false) }
    ScrollPage {
        val pending = Billing.unallocated(bundle, payments)
        Text(bundle.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("实付总额", style = MaterialTheme.typography.labelLarge)
                Text(moneyText(bundle.total), style = MaterialTheme.typography.headlineLargeEmphasized)
                if (pending.signum() > 0) {
                    Text("待分摊", style = MaterialTheme.typography.labelLarge)
                    Text(displayAmount(state.fx.display(pending), state.fx.baseCurrency), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { navigate(Screen(Page.EDIT_BUNDLE, id)) }) {
                Icon(Icons.Default.Edit, null)
                Text("编辑", Modifier.padding(start = 8.dp))
            }
            TextButton(onClick = { history(RecordKind.BUNDLE, id) }) { Text("修改历史") }
        }
        FormGroup {
            DetailLine("付款日期", dateText(bundle.paidDay))
            DetailLine("服务区间", "${dateText(bundle.startDay)} 至 ${dateText(bundle.endDay)}")
            if (bundle.archived) DetailLine("状态", "已归档")
        }
        SettingsGroup("子订阅分摊") {
            if (payments.isEmpty()) Text("尚未关联子订阅", color = MaterialTheme.colorScheme.onSurfaceVariant)
            payments.forEachIndexed { index, payment ->
                val subscription = state.subscriptions.getValue(payment.subscriptionId)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val stackAction = maxWidth < 344.dp * LocalDensity.current.fontScale
                    val paymentAction: @Composable () -> Unit = {
                        TextButton(onClick = { navigate(Screen(Page.PAYMENT, payment.id)) }) { Text("付费详情") }
                    }
                    SegmentedListItem(onClick = { navigate(Screen(Page.SUBSCRIPTION, subscription.id)) },
                        shapes = ListItemDefaults.segmentedShapes(index, payments.size),
                        leadingContent = { SubscriptionAvatar(subscription) },
                        supportingContent = {
                            Column {
                                Text(payment.amount?.let(::moneyText) ?: "待确定分摊额")
                                Text("${dateText(payment.startDay)} 至 ${dateText(payment.endDay)}")
                                if (stackAction) paymentAction()
                            }
                        }, trailingContent = if (stackAction) null else paymentAction) { Text(subscription.name) }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val archiveLabel = if (bundle.archived) "取消归档" else "归档"
            TextButton(enabled = !actions.busy, onClick = {
                actions.update("$archiveLabel ${bundle.name}") { current ->
                    val entry = requireNotNull(current.bundles[id]) { "找不到联合会员" }
                    current.copy(bundles = current.bundles + (id to entry.copy(archived = !bundle.archived)))
                }
            }) { Text(archiveLabel) }
            TextButton(enabled = !actions.busy, onClick = { confirmingDeletion = true },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("删除") }
        }
    }
    if (confirmingDeletion) {
        ConfirmDialog(
            title = "删除联合会员",
            message = "删除「${bundle.name}」后，账本保留实付、待分摊余额和子订阅的付费记录。",
            confirm = "删除",
            dismiss = { confirmingDeletion = false },
        ) {
            confirmingDeletion = false
            actions.update("删除联合会员 ${bundle.name}", done = back) { Billing.removeBundle(it, id) }
        }
    }
}

@Serializable
private data class BundleMemberDraft(
    val id: String,
    val existing: Boolean,
    val name: String,
    val startDay: Long,
    val endDay: Long,
    val weight: String = "",
    val fixed: String = "",
    val duration: String? = null,
    val category: String = "",
    val previousWeight: Money? = null,
    val previousFixed: Money? = null,
)

private val memberDraftSaver = listSaver<List<BundleMemberDraft>, String>(
    save = { drafts -> drafts.map { Json.encodeToString(it) } },
    restore = { saved -> saved.map { Json.decodeFromString<BundleMemberDraft>(it) } },
)

@Composable
internal fun BundleForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit) {
    val existing = state.bundles[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到联合会员")
    val purchaseId = rememberSaveable(id) { existing?.id ?: newId() }
    val today = BeijingCalendar.today()
    var name by rememberSaveable(id) { mutableStateOf(existing?.name.orEmpty()) }
    var paid by rememberSaveable(id) { mutableStateOf(existing?.paidDay ?: today) }
    var start by rememberSaveable(id) { mutableStateOf(existing?.startDay ?: today) }
    var end by rememberSaveable(id) { mutableStateOf(existing?.endDay ?: Billing.advance(today, CycleUnit.MONTH, 1)) }
    var amount by rememberSaveable(id) { mutableStateOf(existing?.total?.amount.orEmpty()) }
    var currency by rememberSaveable(id) { mutableStateOf(existing?.total?.currency ?: state.fx.baseCurrency) }
    var base by rememberSaveable(id) {
        mutableStateOf(existing?.total?.takeIf { it.currency != state.fx.baseCurrency }?.let(state.fx::inputBase).orEmpty())
    }
    var choosing by rememberSaveable(id) { mutableStateOf(false) }
    var drafts by rememberSaveable(id, stateSaver = memberDraftSaver) {
        mutableStateOf(initialBundleDrafts(state, existing))
    }
    val candidates = state.subscriptions.values.filter { sub ->
        sub.status != SubscriptionStatus.ARCHIVED && drafts.none { it.id == sub.id }
    }.sortedBy(Subscription::name)
    val preview = remember(state, drafts, amount, currency, base, existing) {
        if (amount.isBlank()) null else try {
            val total = state.money(amount, currency, base, existing?.total)
            Result.success(Billing.allocateBundle(total, drafts.map { it.part(state) }))
        } catch (invalid: IllegalArgumentException) {
            Result.failure(invalid)
        }
    }

    ScrollPage {
        FormGroup {
            TextField("联合会员名称", name, { name = it })
            MoneyFields("实付总额", amount, { amount = it; base = "" }, currency, { currency = it; base = "" }, base, { base = it })
            DateField("付款日期", paid) { paid = it }
        }
        FormGroup("服务区间") {
            DateField("服务起始日", start) { selected ->
                drafts = drafts.map { if (it.startDay == start) it.copy(startDay = selected) else it }
                start = selected
            }
            DateField("到期日", end) { selected ->
                drafts = drafts.map { if (it.endDay == end) it.copy(endDay = selected) else it }
                end = selected
            }
        }
        Section("子订阅分摊")
        for ((index, draft) in drafts.withIndex()) {
            val estimated = preview?.getOrNull()?.amounts?.get(index)
            val share = if (preview?.isSuccess == true) estimated?.let(::moneyText) ?: "待确定" else null
            key(draft.id) {
                MemberForm(draft, state.fx.baseCurrency, share, !draft.existing || drafts.size == 1,
                    { updated -> drafts = drafts.map { if (it.id == draft.id) updated else it } }) {
                    drafts = drafts.filterNot { it.id == draft.id }
                }
            }
        }
        preview?.getOrNull()?.let { allocation ->
            DetailLine("待分摊", displayAmount(state.fx.display(allocation.unallocated), state.fx.baseCurrency))
        }
        preview?.exceptionOrNull()?.let { Text(it.message ?: "分摊金额无效", color = MaterialTheme.colorScheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { choosing = true }, enabled = candidates.isNotEmpty() && !actions.busy) {
                Text("关联已有订阅")
            }
            OutlinedButton(onClick = {
                drafts = drafts + BundleMemberDraft(newId(), false, "", start, end)
            }, enabled = !actions.busy) {
                Icon(Icons.Default.Add, null)
                Text("新建子订阅", Modifier.padding(start = 6.dp))
            }
        }
        SaveButton(actions.busy) {
            val chosenName = name.trim()
            val chosenAmount = amount
            val chosenCurrency = currency
            val chosenBase = base
            val chosenPaidDay = paid
            val chosenStartDay = start
            val chosenEndDay = end
            val chosenMembers = drafts
            actions.update(if (existing == null) "新建联合会员 $chosenName" else "编辑联合会员 $chosenName", done = back) { current ->
                val currentBundle = if (id.isEmpty()) null else requireNotNull(current.bundles[id]) { "找不到联合会员" }
                val bundle = Bundle(
                    id = purchaseId,
                    name = chosenName,
                    total = current.money(chosenAmount, chosenCurrency, chosenBase, currentBundle?.total),
                    paidDay = chosenPaidDay,
                    startDay = chosenStartDay,
                    endDay = chosenEndDay,
                    archived = currentBundle?.archived ?: false,
                )
                val parts = chosenMembers.map { it.part(current) }
                Billing.saveBundle(current, bundle, parts)
            }
        }
    }
    if (choosing) {
        MemberPicker(candidates, dismiss = { choosing = false }) { sub ->
            drafts = drafts + BundleMemberDraft(sub.id, true, sub.name, start, end,
                sub.standardPrice?.let(state.fx::inputBase).orEmpty(), previousWeight = sub.standardPrice)
            choosing = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemberPicker(candidates: List<Subscription>, dismiss: () -> Unit, select: (Subscription) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query, candidates) {
        val text = query.trim()
        candidates.filter { it.name.contains(text, true) || it.category.contains(text, true) }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val sheet = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item(key = "title") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("关联已有订阅", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                    IconButton(onClick = dismiss) { Icon(Icons.Default.Close, "关闭订阅选择") }
                }
            }
            item(key = "search") {
                OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("搜索名称或分类") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = if (query.isEmpty()) null else ({
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清除搜索") }
                    }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }))
            }
            if (matches.isEmpty()) item(key = "empty") {
                Text("没有匹配的订阅", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(matches, key = Subscription::id) { sub ->
                ListItem(onClick = { select(sub) }, leadingContent = { SubscriptionAvatar(sub) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    supportingContent = if (sub.category.isBlank()) null else ({ Text(sub.category) })) { Text(sub.name) }
            }
        }
    }
}

@Composable
private fun MemberForm(draft: BundleMemberDraft, currency: String, share: String?, initiallyExpanded: Boolean,
                       change: (BundleMemberDraft) -> Unit, remove: () -> Unit) {
    var expanded by rememberSaveable(draft.id) { mutableStateOf(initiallyExpanded) }
    OutlinedCard(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        ListItem(headlineContent = { Text(draft.name.ifBlank { "新建子订阅" }) },
            supportingContent = if (!expanded && share != null) ({ Text("分摊金额 · $share") }) else null,
            trailingContent = { Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .clickable(onClickLabel = if (expanded) "收起分摊设置" else "展开分摊设置") { expanded = !expanded })
        if (expanded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!draft.existing) {
                TextField("子订阅名称", draft.name, { change(draft.copy(name = it)) })
                TextField("分类", draft.category, { change(draft.copy(category = it)) })
            }
            DateField("服务起始日", draft.startDay) { change(draft.copy(startDay = it)) }
            ConnectedChoices(listOf(false, true), draft.duration != null, { if (it) "按天数" else "到期日" }) { byDuration ->
                if (byDuration) change(draft.copy(duration = draft.duration ?: (draft.endDay - draft.startDay).toString()))
                else change(draft.copy(endDay = draft.durationEnd() ?: draft.endDay, duration = null))
            }
            if (draft.duration == null) {
                DateField("到期日", draft.endDay) { change(draft.copy(endDay = it)) }
            } else {
                TextField("权益天数", draft.duration, { change(draft.copy(duration = it)) }, KeyboardType.Number)
                draft.durationEnd()?.let { DetailLine("到期日", dateText(it)) }
            }
            TextField("标准价（$currency）", draft.weight, { change(draft.copy(weight = it)) }, KeyboardType.Decimal)
            TextField("手填分摊（$currency）", draft.fixed, { change(draft.copy(fixed = it)) }, KeyboardType.Decimal)
            share?.let { DetailLine("分摊金额", it) }
            TextButton(onClick = remove, modifier = Modifier.align(Alignment.End)) { Text("移除") }
        }
    }
}

private fun BundleMemberDraft.durationEnd(): Long? {
    val days = duration?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    return (startDay + days).takeIf { it <= LocalDate.MAX.toEpochDay() }
}

private fun BundleMemberDraft.part(state: LedgerState): BundlePart {
    val end = if (duration == null) endDay else requireNotNull(durationEnd()) { "请输入有效的权益天数" }
    require(end > startDay) { "子订阅到期日必须晚于服务起始日" }
    val sub = if (existing) requireNotNull(state.subscriptions[id]) { "找不到子订阅 $name" }
        else Subscription(id, name.trim(), category.trim(), startDay, TrackingMode.MANUAL)
    fun entered(input: String, previous: Money?): Money? {
        if (input.isBlank()) return null
        val value = input.trim().toBigDecimalOrNull()
        require(value != null && value.signum() >= 0) { "标准价和分摊金额须为非负数字" }
        if (previous != null && value.compareTo(state.fx.display(previous.base.toBigDecimal())) == 0) return previous
        return state.money(input, state.fx.baseCurrency, null)
    }
    return BundlePart(sub, startDay, end, entered(weight, previousWeight), entered(fixed, previousFixed))
}

private fun initialBundleDrafts(state: LedgerState, bundle: Bundle?): List<BundleMemberDraft> {
    if (bundle == null) return emptyList()
    return state.payments.values.filter { it.bundleId == bundle.id }.map { payment ->
        val subscription = state.subscriptions.getValue(payment.subscriptionId)
        BundleMemberDraft(
            id = subscription.id,
            existing = true,
            name = subscription.name,
            startDay = payment.startDay,
            endDay = payment.endDay,
            weight = payment.bundleWeight?.let(state.fx::inputBase).orEmpty(),
            fixed = payment.bundleFixed?.let(state.fx::inputBase).orEmpty(),
            previousWeight = payment.bundleWeight,
            previousFixed = payment.bundleFixed,
        )
    }.sortedBy(BundleMemberDraft::name)
}

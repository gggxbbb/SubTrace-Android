package icu.gxb.subtrace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Composable
internal fun BundleList(state: LedgerState, open: (String) -> Unit) {
    if (state.bundles.isEmpty()) return EmptyPage("暂无联合会员")
    val ordered = state.bundles.values.sortedWith(compareByDescending(Bundle::paidDay).thenBy(Bundle::name))
    val members = state.payments.values.groupingBy(Payment::bundleId).eachCount()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
    ) {
        items(ordered.filterNot(Bundle::archived), key = Bundle::id) { bundle ->
            BundleListItem(bundle, members[bundle.id] ?: 0, open)
        }
        val archived = ordered.filter(Bundle::archived)
        if (archived.isNotEmpty()) {
            item { Column(Modifier.padding(top = 20.dp, bottom = 8.dp)) { Section("已归档") } }
            items(archived, key = Bundle::id) { bundle ->
                BundleListItem(bundle, members[bundle.id] ?: 0, open)
            }
        }
    }
}

@Composable
private fun BundleListItem(bundle: Bundle, memberCount: Int, open: (String) -> Unit) {
    ListItem(
        modifier = Modifier.clickable { open(bundle.id) },
        headlineContent = { Text(bundle.name) },
        supportingContent = { Text("${dateText(bundle.startDay)} 至 ${dateText(bundle.endDay)} · $memberCount 项订阅") },
        trailingContent = { Text(moneyText(bundle.total)) },
    )
    HorizontalDivider()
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
        Text(moneyText(bundle.total), style = MaterialTheme.typography.headlineMedium)
        val pending = Billing.unallocated(bundle, payments)
        if (pending.signum() > 0) DetailLine("待分摊", displayAmount(state.fx.display(pending), state.fx.baseCurrency))
        DetailLine("付款日期", dateText(bundle.paidDay))
        DetailLine("服务区间", "${dateText(bundle.startDay)} 至 ${dateText(bundle.endDay)}")
        if (bundle.archived) DetailLine("状态", "已归档")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { navigate(Screen(Page.EDIT_BUNDLE, id)) }) { Text("编辑") }
            TextButton(onClick = { history(RecordKind.BUNDLE, id) }) { Text("修改历史") }
        }
        HorizontalDivider()
        Section("子订阅分摊")
        for (payment in payments) {
            val subscription = state.subscriptions.getValue(payment.subscriptionId)
            ListItem(
                modifier = Modifier.clickable { navigate(Screen(Page.SUBSCRIPTION, subscription.id)) },
                headlineContent = { Text(subscription.name) },
                supportingContent = {
                    Text("${payment.amount?.let(::moneyText) ?: "待确定分摊额"} · ${dateText(payment.startDay)} 至 ${dateText(payment.endDay)}")
                },
                trailingContent = {
                    TextButton(onClick = { navigate(Screen(Page.PAYMENT, payment.id)) }) { Text("付费详情") }
                },
            )
            HorizontalDivider()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val archiveLabel = if (bundle.archived) "取消归档" else "归档"
            TextButton(enabled = !actions.busy, onClick = {
                actions.update("$archiveLabel ${bundle.name}") { current ->
                    val entry = requireNotNull(current.bundles[id]) { "找不到联合会员" }
                    current.copy(bundles = current.bundles + (id to entry.copy(archived = !bundle.archived)))
                }
            }) { Text(archiveLabel) }
            TextButton(enabled = !actions.busy, onClick = { confirmingDeletion = true }) { Text("删除") }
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
        TextField("联合会员名称", name, { name = it })
        MoneyFields("实付总额", amount, { amount = it; base = "" }, currency, { currency = it; base = "" }, base, { base = it })
        DateField("付款日期", paid) { paid = it }
        DateField("服务起始日", start) { selected ->
            drafts = drafts.map { if (it.startDay == start) it.copy(startDay = selected) else it }
            start = selected
        }
        DateField("到期日", end) { selected ->
            drafts = drafts.map { if (it.endDay == end) it.copy(endDay = selected) else it }
            end = selected
        }
        HorizontalDivider()
        Section("子订阅分摊")
        for ((index, draft) in drafts.withIndex()) {
            val estimated = preview?.getOrNull()?.amounts?.get(index)
            val share = if (preview?.isSuccess == true) estimated?.let(::moneyText) ?: "待确定" else null
            MemberForm(draft, state.fx.baseCurrency, share, { updated -> drafts = drafts.map { if (it.id == draft.id) updated else it } }) {
                drafts = drafts.filterNot { it.id == draft.id }
            }
        }
        preview?.getOrNull()?.let { allocation ->
            DetailLine("待分摊", displayAmount(state.fx.display(allocation.unallocated), state.fx.baseCurrency))
        }
        preview?.exceptionOrNull()?.let { Text(it.message ?: "分摊金额无效", color = MaterialTheme.colorScheme.error) }
        OutlinedButton(
            onClick = { choosing = true },
            modifier = Modifier.fillMaxWidth(),
            enabled = candidates.isNotEmpty() && !actions.busy,
        ) { Text("关联已有订阅") }
        OutlinedButton(onClick = {
            drafts = drafts + BundleMemberDraft(newId(), false, "", start, end)
        }, modifier = Modifier.fillMaxWidth(), enabled = !actions.busy) { Text("新建子订阅") }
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
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("关联已有订阅") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(candidates, key = Subscription::id) { sub ->
                        val support: (@Composable () -> Unit)? = if (sub.category.isBlank()) null else ({ Text(sub.category) })
                        ListItem(
                            modifier = Modifier.clickable {
                                drafts = drafts + BundleMemberDraft(sub.id, true, sub.name, start, end,
                                    sub.standardPrice?.let(state.fx::inputBase).orEmpty(), previousWeight = sub.standardPrice)
                                choosing = false
                            },
                            headlineContent = { Text(sub.name) },
                            supportingContent = support,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun MemberForm(draft: BundleMemberDraft, currency: String, share: String?, change: (BundleMemberDraft) -> Unit, remove: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (draft.existing) draft.name else "新建子订阅", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = remove) { Text("移除") }
            }
            if (!draft.existing) {
                TextField("子订阅名称", draft.name, { change(draft.copy(name = it)) })
                TextField("分类", draft.category, { change(draft.copy(category = it)) })
            }
            DateField("服务起始日", draft.startDay) { change(draft.copy(startDay = it)) }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = draft.duration == null, onClick = {
                    change(draft.copy(endDay = draft.durationEnd() ?: draft.endDay, duration = null))
                }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("到期日") }
                SegmentedButton(selected = draft.duration != null, onClick = {
                    change(draft.copy(duration = draft.duration ?: (draft.endDay - draft.startDay).toString()))
                }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("按天数") }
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
        else Subscription(id, name.trim(), category.trim(), startDay, TrackingMode.MANUAL, autoRenew = false)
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

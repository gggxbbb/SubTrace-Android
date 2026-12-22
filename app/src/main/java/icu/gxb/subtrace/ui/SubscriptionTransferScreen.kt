package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.eventlog.LedgerCommand
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.rememberBusinessDay

@Composable
internal fun SubscriptionTransferScreen(initial: LedgerState, id: String, actions: LedgerActions, completed: (String) -> Unit) {
    val state by actions.store.state.collectAsStateWithLifecycle(initialValue = initial)
    val repository by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val ledger = (repository as? RepositoryState.Ready)?.ledger ?: return LoadingLedger()
    val source = state.subscriptions[id] ?: return EmptyPage("找不到订阅")
    val owner = LedgerId(id)
    val today = rememberBusinessDay(ledger.timezone)
    val requestId = rememberSaveable(id) { newId() }
    var merge by rememberSaveable(id) { mutableStateOf(true) }
    var target by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var name by rememberLedgerText(id) { "" }
    var useSourceCategory by rememberSaveable(id) { mutableStateOf(false) }
    var effectiveDay by rememberSaveable(id) { mutableStateOf(today) }
    var chosenEntitlements by rememberSaveable(id) { mutableStateOf(ArrayList<String>()) }
    var chosenCash by rememberSaveable(id) { mutableStateOf(ArrayList<String>()) }
    var chosenCredits by rememberSaveable(id) { mutableStateOf(ArrayList<String>()) }
    var awaitingReview by rememberSaveable(id) { mutableStateOf(false) }
    val review = actions.formReviews[requestId]
    LaunchedEffect(awaitingReview, review) {
        if (awaitingReview && review == null) { awaitingReview = false; actions.tell("请重新预览订阅移交") }
    }
    val targets = state.subscriptions.values.filter { it.id != id }.sortedBy { it.name }
    val entitlements = ledger.entitlements.values.filter { it.subscription == owner }.sortedByDescending { it.definition.start }
    val cash = ledger.cash.values.filter { it.subscription == owner }.sortedByDescending { it.on }
    val credits = ledger.merchantBalances.values.filter { it.subscription == owner }.sortedByDescending { it.on }
    fun selection(old: ArrayList<String>, key: String) = ArrayList(if (key in old) old - key else old + key)
    val description = if (merge) "合并订阅" else "拆分订阅"
    ScrollPage {
        Section(source.name)
        SelectField("操作", merge, listOf(true, false), { if (it) "合并到已有订阅" else "拆分为新订阅" }) { merge = it }
        DateField("生效日期", effectiveDay) { effectiveDay = it }
        if (merge) {
            SelectField("目标订阅", target, targets.map { it.id }, { key -> targets.firstOrNull { it.id == key }?.let { item ->
                listOfNotNull(item.name, item.account).joinToString(" · ")
            } ?: "请选择" }) { target = it }
            SelectField("合并后的分类", useSourceCategory, listOf(false, true), { if (it) "来源分类 · ${source.category.ifBlank { "未分类" }}"
                else "目标分类 · ${state.subscriptions[target]?.category.orEmpty().ifBlank { "未分类" }}" }) { useSourceCategory = it }
            DetailLine("移交记录", "权益 ${entitlements.size} 项 · 付款 ${cash.size} 笔 · 余额 ${credits.size} 批")
        } else {
            TextField("新订阅名称", name, { name = it })
            FormGroup("移交权益") {
                if (entitlements.isEmpty()) Text("暂无权益")
                for (item in entitlements) {
                    val key = item.id.value
                    FilterChip(key in chosenEntitlements, { chosenEntitlements = selection(chosenEntitlements, key) }, label = {
                        Text("${ledger.plans.getValue(item.definition.plan).name} · ${servicePeriodText(item.definition.start, item.actualEnd)}")
                    })
                }
            }
            if (cash.isNotEmpty()) FormGroup("移交付款") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in cash) FilterChip(item.id.value in chosenCash, { chosenCash = selection(chosenCash, item.id.value) }, label = {
                        Text("${dateText(item.on)} · ${recordedAmountText(item.original)}")
                    })
                }
            }
            if (credits.isNotEmpty()) FormGroup("移交余额") {
                for (item in credits) FilterChip(item.id.value in chosenCredits, { chosenCredits = selection(chosenCredits, item.id.value) }, label = {
                    Text("${creditSourceText(item.source)} · ${dateText(item.on)} · ${item.remainingOriginal?.let(::recordedAmountText) ?: "金额未知"}")
                })
            }
        }
        Button(enabled = !actions.busy && if (merge) target != null else name.isNotBlank() &&
            (chosenEntitlements.isNotEmpty() || chosenCash.isNotEmpty() || chosenCredits.isNotEmpty()), onClick = {
            actions.run {
                val destination = LedgerId(if (merge) requireNotNull(target) else requestId)
                val command = if (merge) LedgerCommand.MergeSubscriptions(owner, destination, effectiveDay, useSourceCategory)
                    else LedgerCommand.SplitSubscription(owner, destination, name.trim(), effectiveDay, chosenEntitlements.map(::LedgerId), chosenCash.map(::LedgerId), chosenCredits.map(::LedgerId))
                val prepared = requireNotNull(actions.store.prepareCommand(description, ledger.facts.head!!.value, command)) { "没有需要保存的变更" }
                val after = prepared.preview.result
                val moved = after.entitlements.values.filter { it.subscription == destination && prepared.before.entitlements[it.id]?.subscription == owner }
                val movedCash = after.cash.values.filter { it.subscription == destination && prepared.before.cash[it.id]?.subscription == owner }
                val movedCredits = after.merchantBalances.values.filter { it.subscription == destination && prepared.before.merchantBalances[it.id]?.subscription == owner }
                val details = buildList {
                    add("${source.name} → ${after.subscriptions.getValue(destination).profile.name} · ${dateText(effectiveDay)}")
                    add("移交权益 ${moved.size} 项、付款 ${movedCash.size} 笔、余额 ${movedCredits.size} 批")
                    if (moved.isNotEmpty()) add(prepared.describeEntries(moved.mapTo(mutableSetOf()) { it.id.value }))
                    movedCash.forEach { add("付款 ${dateText(it.on)} · ${recordedAmountText(it.original)}") }
                    movedCredits.forEach { add("余额 ${dateText(it.on)} · ${it.remainingOriginal?.let(::recordedAmountText) ?: "金额未知"}") }
                    addAll(prepared.preview.warnings.map { it.message })
                }.joinToString("\n")
                actions.formReviews[requestId] = prepared to details
                awaitingReview = true
            }
        }) { Text("预览移交") }
    }
    review?.let { (prepared, details) ->
        ConfirmDialog("确认$description", details, "确认保存", { awaitingReview = false; actions.formReviews.remove(requestId) }) {
            val destination = if (merge) requireNotNull(target) else requestId
            awaitingReview = false
            actions.formReviews.remove(requestId)
            actions.run { actions.savePreparedWithUndo(prepared, "已保存$description", { completed(destination) }, warningsConfirmed = true) }
        }
    }
}

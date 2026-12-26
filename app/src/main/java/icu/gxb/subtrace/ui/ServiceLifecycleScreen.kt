package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.CoverageKind
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.EntitlementSource
import icu.gxb.subtrace.data.eventlog.EntitlementTimeline
import icu.gxb.subtrace.data.eventlog.LedgerCommand
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.PauseMode
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.ServiceRegistrationKind
import icu.gxb.subtrace.data.eventlog.eventUnit
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.originalCurrencyCode
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.rememberBusinessDay
import java.io.IOException
import kotlinx.coroutines.CancellationException

private enum class ServiceAction(val label: String) {
    REGISTER("登记权益"), PAUSE("暂停权益"), RESUME("恢复权益"), END("结束权益"), SCHEDULE("计划套餐变更"), RENEWAL("调整自动续费"),
}

private fun serviceKindText(kind: ServiceRegistrationKind) = when (kind) {
    ServiceRegistrationKind.TRIAL -> "试用"
    ServiceRegistrationKind.GRACE -> "宽限期"
    ServiceRegistrationKind.ADDON -> "附加权益"
    ServiceRegistrationKind.PARALLEL -> "并行权益"
    ServiceRegistrationKind.SWITCH -> "立即更换套餐（无补偿）"
}

private fun entitlementKindText(timeline: EntitlementTimeline): String = when {
    timeline.definition.source == EntitlementSource.TRIAL -> "试用"
    timeline.definition.source == EntitlementSource.GRACE -> "宽限期"
    timeline.definition.coverage == CoverageKind.ADDON -> "附加权益"
    timeline.definition.coverage == CoverageKind.PARALLEL -> "并行权益"
    timeline.lifetime -> "终身权益"
    else -> "主权益"
}

private fun noticeKindText(kind: LedgerNoticeKind): String = when (kind) {
    LedgerNoticeKind.RENEWAL -> "续费"
    LedgerNoticeKind.ESTIMATED_RENEWAL -> "预计续费"
    LedgerNoticeKind.EXPIRY -> "到期不续"
    LedgerNoticeKind.TRIAL_END -> "试用结束"
    LedgerNoticeKind.FIRST_CHARGE -> "预计首次扣款"
    LedgerNoticeKind.GRACE_END -> "宽限期结束"
    LedgerNoticeKind.ADDON_END -> "附加权益到期"
    LedgerNoticeKind.PRICE_INCREASE -> "价格上涨"
    LedgerNoticeKind.SERVICE_START -> "预购权益生效"
    LedgerNoticeKind.PAUSE_END -> "暂停结束"
    LedgerNoticeKind.PLAN_CHANGE -> "套餐变更生效"
    LedgerNoticeKind.CASH_PENDING -> "补录付款金额"
}

@Composable
internal fun ServiceLifecycleScreen(initialState: LedgerState, subscriptionId: String, actions: LedgerActions) {
    val state by actions.store.state.collectAsStateWithLifecycle(initialValue = initialState)
    val repository by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val compiled = (repository as? RepositoryState.Ready)?.ledger ?: return LoadingLedger()
    val today = rememberBusinessDay(compiled.timezone)
    val subscription = state.subscriptions[subscriptionId] ?: return EmptyPage("找不到订阅")
    val owner = LedgerId(subscriptionId)
    val entitlements = remember(compiled, owner) { compiled.entitlements.values.filter { it.subscription == owner }.sortedByDescending { it.definition.start } }
    val queries = remember(compiled) { LedgerQueries(compiled) }
    val notices = remember(queries, today, owner) { queries.notices(today).filter { it.subscription == owner } }
    val pauses = remember(compiled) { compiled.facts.activeFacts.filter { it.payload is LedgerEventPayload.EntitlementPause }.toList() }
    val resumes = remember(compiled) { compiled.facts.activeFacts.mapNotNull { (it.payload as? LedgerEventPayload.EntitlementResume)?.let { event -> event.pause to event.on.day.toEpochDay() } }.toMap() }
    var action by rememberSaveable { mutableStateOf<ServiceAction?>(null) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    fun open(operation: ServiceAction, id: LedgerId? = null) { action = operation; target = id?.value }
    ScrollPage {
        Text(subscription.name, style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { open(ServiceAction.REGISTER) }) { Text("登记权益") }
            FilledTonalButton(onClick = { open(ServiceAction.SCHEDULE) }) { Text("计划套餐变更") }
            FilledTonalButton(onClick = { open(ServiceAction.RENEWAL) }) { Text("调整自动续费") }
        }
        FormGroup("续费规则") {
            DetailLine("自动续费", if (queries.renewalEnabled(owner, today)) "已启用" else "已取消")
            for (notice in notices.filter { it.kind == LedgerNoticeKind.PLAN_CHANGE }) {
                val schedule = compiled.facts.facts.getValue(notice.fact).payload as LedgerEventPayload.PlanSchedule
                DetailLine("计划生效", "${dateText(notice.day)} · ${compiled.plans.getValue(schedule.plan).name}")
            }
        }
        if (entitlements.isEmpty()) Text("暂无已登记权益", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (timeline in entitlements) {
            FormGroup(compiled.plans.getValue(timeline.definition.plan).name) {
                DetailLine("权益类型", entitlementKindText(timeline))
                DetailLine("服务区间", servicePeriodText(timeline.definition.start, timeline.actualEnd))
                DetailLine("已登记成本", ledgerValueText(queries.entitlementCost(timeline.id), compiled.exchange.display.code.value))
                val trial = compiled.facts.facts[timeline.id]?.payload as? LedgerEventPayload.EntitlementTrial
                if (notices.any { it.kind == LedgerNoticeKind.FIRST_CHARGE && it.fact == timeline.id }) {
                    trial?.firstChargeDate?.let { DetailLine("预计首次扣款", "${it.value}${trial.firstCharge?.let { charge -> " · ${recordedAmountText(charge)}" }.orEmpty()}") }
                }
                for (fact in pauses.filter { (it.payload as LedgerEventPayload.EntitlementPause).entitlement == timeline.id }) {
                    val pause = fact.payload as LedgerEventPayload.EntitlementPause
                    val ended = resumes[fact.id] ?: pause.end.day.toEpochDay()
                    DetailLine(pauseModeText(pause.mode), "${pause.start.value} 至 ${dateText(ended)}")
                    if (today >= pause.start.day.toEpochDay() && (resumes[fact.id] == null || today < ended)) {
                        TextButton(onClick = { open(ServiceAction.RESUME, fact.id) }) { Text("提前恢复") }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (timeline.definition.source in setOf(EntitlementSource.TRIAL, EntitlementSource.GRACE) || timeline.definition.coverage != CoverageKind.PRIMARY) {
                        TextButton(onClick = { open(ServiceAction.REGISTER, timeline.id) }) { Text("编辑权益") }
                    }
                    if (timeline.actualEnd == null || timeline.actualEnd > today) {
                        TextButton(onClick = { open(ServiceAction.PAUSE, timeline.id) }) { Text("暂停") }
                        TextButton(onClick = { open(ServiceAction.END, timeline.id) }) { Text("结束权益") }
                    }
                }
            }
        }
    }
    val selected = action
    if (selected != null) ServiceOperationDialog(selected, target?.let(::LedgerId), state, compiled, owner, today, actions) { action = null; target = null }
}

@Composable
private fun ServiceOperationDialog(action: ServiceAction, target: LedgerId?, state: LedgerState, compiled: CompiledLedger, owner: LedgerId,
    today: Long, actions: LedgerActions, dismiss: () -> Unit) {
    val subscription = state.subscriptions.getValue(owner.value)
    val query = remember(compiled) { LedgerQueries(compiled) }
    val timeline = target?.let(compiled.entitlements::get)
    val pause = target?.let { compiled.facts.facts[it]?.payload as? LedgerEventPayload.EntitlementPause }
    val editing = action == ServiceAction.REGISTER && timeline != null
    val trial = if (editing) target?.let { compiled.facts.facts[it]?.payload as? LedgerEventPayload.EntitlementTrial } else null
    val priorPayment = if (editing) target?.value?.let(state.payments::get) else null
    val oldCash = if (editing) compiled.allocations.firstOrNull { it.destination.reference == target }?.cash?.let { compiled.facts.facts[it]?.payload as? LedgerEventPayload.CashPay } else null
    val originalAmount = oldCash?.amount as? RecordedAmount.Known
    val originalKind = when {
        timeline?.definition?.source == EntitlementSource.GRACE -> ServiceRegistrationKind.GRACE
        timeline?.definition?.coverage == CoverageKind.ADDON -> ServiceRegistrationKind.ADDON
        timeline?.definition?.coverage == CoverageKind.PARALLEL -> ServiceRegistrationKind.PARALLEL
        else -> ServiceRegistrationKind.TRIAL
    }
    val originalMode = when {
        oldCash?.amount == RecordedAmount.Pending -> CashEntryMode.PENDING
        oldCash?.amount == RecordedAmount.UserUnknown -> CashEntryMode.USER_UNKNOWN
        originalAmount != null && priorPayment?.amount != null -> CashEntryMode.KNOWN
        originalAmount != null -> CashEntryMode.UNCONVERTED
        editing && timeline?.definition?.declaredAmount == RecordedAmount.UserUnknown -> CashEntryMode.UNRECORDED
        editing && originalKind !in setOf(ServiceRegistrationKind.TRIAL, ServiceRegistrationKind.GRACE) -> CashEntryMode.UNRECORDED
        else -> CashEntryMode.FREE
    }
    val ownerEntitlements = compiled.entitlements.values.filter { it.subscription == owner }
    val registrationId = rememberSaveable { if (editing) requireNotNull(target).value else newId() }
    var kind by rememberSaveable { mutableStateOf(originalKind) }
    var name by rememberLedgerText { if (editing) compiled.plans.getValue(requireNotNull(timeline).definition.plan).name else subscription.name }
    var start by rememberSaveable { mutableStateOf(when {
        editing -> requireNotNull(timeline).definition.start
        pause != null -> today.coerceIn(pause.start.day.toEpochDay(), pause.end.day.toEpochDay())
        action == ServiceAction.SCHEDULE -> query.coverageEnd(owner, today)?.coerceAtLeast(today) ?: today
        action == ServiceAction.END -> today
        else -> maxOf(today, timeline?.definition?.start ?: today)
    }) }
    var end by rememberSaveable { mutableStateOf(if (editing) requireNotNull(timeline?.definition?.end) else start + 7) }
    var period by rememberSaveable { mutableStateOf(CycleUnit.MONTH) }
    var periodCount by rememberSaveable { mutableStateOf("1") }
    var mode by rememberSaveable { mutableStateOf(originalMode) }
    var paid by rememberSaveable { mutableStateOf(oldCash?.on?.day?.toEpochDay() ?: today) }
    var amount by rememberSaveable { mutableStateOf(originalAmount?.value?.value.orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(originalAmount?.currency?.value ?: state.fx.baseCurrency) }
    var conversion by rememberSaveable { mutableStateOf(priorPayment?.amount?.let(state.fx::inputBase).orEmpty()) }
    var pendingReminder by rememberSaveable { mutableStateOf(oldCash?.pendingReminder?.day?.toEpochDay()) }
    var firstCharge by rememberSaveable { mutableStateOf(trial?.firstChargeDate?.day?.toEpochDay()) }
    var firstChargeAmount by rememberSaveable { mutableStateOf((trial?.firstCharge as? RecordedAmount.Known)?.value?.value.orEmpty()) }
    var firstChargeCurrency by rememberSaveable { mutableStateOf((trial?.firstCharge as? RecordedAmount.Known)?.currency?.value ?: state.fx.baseCurrency) }
    var convertsTo by rememberLedgerText { trial?.convertsTo?.let { compiled.plans[it]?.name }.orEmpty() }
    var pauseMode by rememberSaveable { mutableStateOf(PauseMode.EXTEND) }
    var shiftFollowing by rememberSaveable { mutableStateOf(true) }
    var renewalEnabled by rememberSaveable { mutableStateOf(!query.renewalEnabled(owner, today)) }
    var replaced by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var reviewHead by rememberSaveable { mutableStateOf<String?>(null) }
    var resultHead by rememberSaveable { mutableStateOf<String?>(null) }
    var prepared by remember { mutableStateOf<PreparedScreenChange?>(null) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    fun term() = BillingPeriod(period.eventUnit(), requireNotNull(periodCount.toIntOrNull()) { "请输入有效计费周期" })
    fun command(): LedgerCommand = when (action) {
        ServiceAction.REGISTER -> LedgerCommand.RegisterService(owner, LedgerId(registrationId), kind, name.trim(), start, end,
            cashDraft(state, mode, paid, amount, currency, conversion, pendingReminder, priorPayment?.amount)?.let { draft ->
                if (oldCash == null) draft else draft.copy(source = oldCash.source, note = oldCash.note)
            }, mode == CashEntryMode.FREE,
            firstCharge.takeIf { kind == ServiceRegistrationKind.TRIAL }, firstChargeAmount.takeIf { it.isNotBlank() && kind == ServiceRegistrationKind.TRIAL }?.let {
                require(firstCharge != null) { "请先填写预计首次扣款日" }
                RecordedAmount.Known(DecimalValue(enteredDecimal(it, "预计首次扣款").plain()), CurrencyCode(originalCurrencyCode(firstChargeCurrency)))
            }, convertsTo.takeIf { kind == ServiceRegistrationKind.TRIAL && it.isNotBlank() },
            replaced.map(::LedgerId).takeIf { kind == ServiceRegistrationKind.SWITCH }.orEmpty(), if (kind == ServiceRegistrationKind.SWITCH) term() else null)
        ServiceAction.PAUSE -> LedgerCommand.Pause(owner, requireNotNull(target), start, end, pauseMode, shiftFollowing)
        ServiceAction.RESUME -> LedgerCommand.Resume(owner, requireNotNull(target), start, shiftFollowing)
        ServiceAction.END -> LedgerCommand.End(owner, requireNotNull(target), start)
        ServiceAction.SCHEDULE -> LedgerCommand.SchedulePlan(owner, name.trim(), start, term())
        ServiceAction.RENEWAL -> LedgerCommand.Renewal(owner, start, renewalEnabled)
    }
    val description = "${action.label} · ${subscription.name}"
    LaunchedEffect(reviewHead, compiled.facts.head) {
        if (resultHead != null && resultHead == compiled.facts.head?.value) { dismiss(); return@LaunchedEffect }
        val head = reviewHead ?: return@LaunchedEffect
        if (prepared == null) {
            problem = try {
                inputError {
                    prepared = requireNotNull(actions.store.prepareCommand(description, head, command())) { "没有需要保存的变更" }
                    resultHead = prepared?.preview?.transaction?.newHead
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: IOException) { error.message ?: "无法读取账本" }
            catch (error: IllegalStateException) { error.message ?: "无法预览权益变更" }
            if (problem != null) reviewHead = null
        }
    }
    val candidate = prepared
    if (candidate != null) {
        val after = candidate.preview.result
        val affected = (candidate.before.entitlements.keys + after.entitlements.keys).filter { candidate.before.entitlements[it] != after.entitlements[it] }.mapTo(linkedSetOf()) { it.value }
        val beforeNotices = LedgerQueries(candidate.before).notices(today).filter { it.subscription == owner }.toSet()
        val afterNotices = LedgerQueries(after).notices(today).filter { it.subscription == owner }.toSet()
        AlertDialog(onDismissRequest = { if (!actions.busy) { prepared = null; reviewHead = null; resultHead = null } }, title = { Text("确认${action.label}") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (affected.isNotEmpty()) Text(candidate.describeEntries(affected))
                else Text("${action.label} · ${dateText(start)}")
                for (notice in (afterNotices - beforeNotices).sortedBy { it.day }) Text("新增提醒 · ${dateText(notice.day)} · ${noticeKindText(notice.kind)}")
                for (notice in (beforeNotices - afterNotices).sortedBy { it.day }) Text("移除提醒 · ${dateText(notice.day)} · ${noticeKindText(notice.kind)}")
                for (warning in candidate.preview.warnings) Text(warning.message, color = MaterialTheme.colorScheme.error)
            } }, confirmButton = { TextButton(enabled = !actions.busy, onClick = {
                actions.run { actions.savePreparedWithUndo(candidate, "已保存${action.label}", {
                    if (afterNotices.any { it.kind == LedgerNoticeKind.CASH_PENDING } || subscription.remindDays.isNotEmpty()) actions.requestReminderPermission()
                    dismiss()
                }, warningsConfirmed = candidate.preview.warnings.isNotEmpty()) }
            }) { Text(if (candidate.preview.warnings.isEmpty()) "确认保存" else "确认重叠并保存") } },
            dismissButton = { TextButton(enabled = !actions.busy, onClick = { prepared = null; reviewHead = null; resultHead = null }) { Text("返回") } })
        return
    }
    AlertDialog(onDismissRequest = { if (!actions.busy) dismiss() }, title = { Text(action.label) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (action == ServiceAction.REGISTER) {
                if (editing) DetailLine("权益类型", serviceKindText(kind))
                else SelectField("权益类型", kind, ServiceRegistrationKind.entries, ::serviceKindText) { kind = it; mode = if (it == ServiceRegistrationKind.TRIAL || it == ServiceRegistrationKind.GRACE) CashEntryMode.FREE else CashEntryMode.UNRECORDED }
                TextField("套餐名称", name, { name = it })
                if (kind == ServiceRegistrationKind.SWITCH) {
                    val candidates = ownerEntitlements.filter { it.definition.coverage == CoverageKind.PRIMARY && (it.actualEnd == null || it.actualEnd > start) }
                    Text("交回的旧权益")
                    for (item in candidates) FilterChip(item.id.value in replaced, onClick = {
                        replaced = ArrayList(if (item.id.value in replaced) replaced - item.id.value else replaced + item.id.value)
                    }, label = { Text("${compiled.plans.getValue(item.definition.plan).name} · ${servicePeriodText(item.definition.start, item.actualEnd)}") })
                }
            }
            if (action == ServiceAction.SCHEDULE) TextField("新套餐名称", name, { name = it })
            DateField(when (action) { ServiceAction.PAUSE -> "暂停日期"; ServiceAction.RESUME -> "实际恢复日期"; ServiceAction.END -> "实际结束日"; ServiceAction.REGISTER -> "服务开始日期"; else -> "生效日期" }, start) { start = it }
            if (action == ServiceAction.REGISTER || action == ServiceAction.PAUSE) DateField(if (action == ServiceAction.PAUSE) "计划恢复日期" else "到期日", end) { end = it }
            if (action == ServiceAction.SCHEDULE || action == ServiceAction.REGISTER && kind == ServiceRegistrationKind.SWITCH) {
                SelectField("计费周期", period, listOf(CycleUnit.DAY, CycleUnit.WEEK, CycleUnit.MONTH, CycleUnit.YEAR), { cycleFrequency(it, 1) }) { period = it }
                TextField("周期数量", periodCount, { periodCount = it }, keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
                if (action == ServiceAction.REGISTER) TextButton(onClick = { periodCount.toIntOrNull()?.takeIf { it > 0 }?.let { end = Billing.advance(start, period, it) } }) { Text("按周期计算到期日") }
            }
            if (action == ServiceAction.REGISTER) {
                CashDraftFields(mode, paid, amount, currency, conversion, pendingReminder, { mode = it }, { paid = it }, { amount = it }, { currency = it; conversion = "" }, { conversion = it }, { pendingReminder = it })
                if (kind == ServiceRegistrationKind.TRIAL) {
                    DateField("预计首次扣款日（可留空）", firstCharge) { firstCharge = it }
                    if (firstCharge != null) {
                        TextButton(onClick = { firstCharge = null; firstChargeAmount = "" }) { Text("清除首次扣款日") }
                        TextField("预计首次扣款金额（可留空）", firstChargeAmount, { firstChargeAmount = it }, keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal)
                        TextField("预计扣款币种", firstChargeCurrency, { firstChargeCurrency = it.uppercase() })
                        TextField("首次扣款套餐（可留空）", convertsTo, { convertsTo = it })
                    }
                }
            }
            if (action == ServiceAction.PAUSE) SelectField("暂停方式", pauseMode, PauseMode.entries, ::pauseModeText) { pauseMode = it }
            if (action == ServiceAction.PAUSE && pauseMode == PauseMode.EXTEND || action == ServiceAction.RESUME && pause?.mode == PauseMode.EXTEND) {
                FilterChip(shiftFollowing, { shiftFollowing = !shiftFollowing }, label = { Text("同步调整后续已购权益") })
            }
            if (action == ServiceAction.RENEWAL) SelectField("自动续费", renewalEnabled, listOf(true, false), { if (it) "恢复自动续费" else "取消自动续费" }) { renewalEnabled = it }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(enabled = !actions.busy && reviewHead == null, onClick = {
        problem = inputError { command() }
        if (problem == null) reviewHead = compiled.facts.head?.value
    }) { Text("预览") } }, dismissButton = { TextButton(enabled = !actions.busy, onClick = dismiss) { Text("取消") } })
}

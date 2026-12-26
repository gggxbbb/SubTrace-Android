package icu.gxb.subtrace.ui

import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.nonInteractiveScrollbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.PlanChangePreview
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.previewBundleChange
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundleAllocation
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.applyFormCategories
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.inferredTerm
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Composable
internal fun BundleList(state: LedgerState, selectedId: String? = null, create: () -> Unit, open: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var includeArchived by rememberSaveable { mutableStateOf(true) }
    if (state.bundles.isEmpty()) return EmptyPage("暂无联合会员", ImageVector.vectorResource(R.drawable.ic_layers),
        "登记一次打包付费，再分摊给各项子订阅。", "新建联合会员", create)
    val ordered = remember(state.bundles) {
        state.bundles.values.sortedWith(compareByDescending(Bundle::paidDay).thenBy(Bundle::name))
    }
    val members = remember(state.payments, state.subscriptions) {
        state.payments.values.filter { it.bundleId != null }.groupBy(Payment::bundleId).mapValues { (_, rows) ->
            rows.map { state.subscriptions.getValue(it.subscriptionId) }.sortedBy(Subscription::name)
        }
    }
    val matching = remember(ordered, members, query, includeArchived) {
        val text = query.trim()
        ordered.filter { bundle ->
            (includeArchived || !bundle.archived) && (bundle.name.contains(text, ignoreCase = true) ||
                members[bundle.id].orEmpty().any { it.name.contains(text, ignoreCase = true) })
        }
    }
    val grid = rememberLazyGridState()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val side = if (maxWidth >= 600.dp) 24.dp else 16.dp
        Column(Modifier.widthIn(max = 1140.dp).fillMaxSize()) {
            Column(Modifier.padding(start = side, top = 12.dp, end = side)) {
                LedgerSearchField(query, { query = it }, "搜索联合会员或子订阅", Modifier.fillMaxWidth())
                FilterChip(includeArchived, { includeArchived = !includeArchived }, label = { Text("包含已归档") })
            }
            if (matching.isEmpty()) {
                EmptyPage("没有符合条件的联合会员", actionLabel = "清除筛选", onAction = {
                    query = ""
                    includeArchived = true
                })
            } else {
                val scrollbar = grid.scrollIndicatorState?.let { Modifier.nonInteractiveScrollbar(it, Orientation.Vertical) } ?: Modifier
                val motion = MaterialTheme.motionScheme
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(280.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)),
                    state = grid, modifier = Modifier.fillMaxWidth().then(scrollbar),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(start = side, top = 8.dp, end = side, bottom = 100.dp + LocalLedgerBottomInset.current),
                ) {
                    for (archived in listOf(false, true)) {
                        val group = matching.filter { it.archived == archived }
                        if (archived && group.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Section("已归档") }
                        items(group, key = Bundle::id) { bundle ->
                            BundleListItem(bundle, members[bundle.id].orEmpty(), selectedId?.let { it == bundle.id },
                                Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()), open)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BundleListItem(bundle: Bundle, members: List<Subscription>, selected: Boolean?, modifier: Modifier, open: (String) -> Unit) {
    Card(onClick = { open(bundle.id) },
        modifier = modifier.fillMaxWidth().semantics { if (selected != null) this.selected = selected },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = if (selected == true) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(bundle.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (selected == true) Icon(Icons.Rounded.Check, null)
            }
            Text(moneyText(bundle.total), style = MaterialTheme.typography.titleMedium.tabularNumbers())
            Text(bundlePeriodText(bundle),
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
    closeDetail: (() -> Unit)? = null,
) {
    val bundle = state.bundles[id] ?: return EmptyPage("找不到联合会员")
    val payments = state.payments.values.filter { it.bundleId == id }.sortedBy { state.subscriptions[it.subscriptionId]?.name }
    val relationship = bundle.relationshipId ?: bundle.id
    val otherPurchases = state.bundles.values.filter { it.id != id && (it.relationshipId ?: it.id) == relationship }.sortedByDescending { it.paidDay }
    var deletionStamp by rememberSaveable(id) { mutableStateOf<String?>(null) }
    ScrollPage {
        val pending = Billing.unallocated(bundle, payments)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(bundle.name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (closeDetail != null) CloseDetailButton(closeDetail)
        }
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("实付总额", style = MaterialTheme.typography.labelLarge)
                Text(moneyText(bundle.total), style = MaterialTheme.typography.headlineLargeEmphasized.tabularNumbers())
                if (pending.signum() > 0) {
                    Text("待分摊", style = MaterialTheme.typography.labelLarge)
                    Text(displayAmount(state.fx.display(pending), state.fx.baseCurrency), style = MaterialTheme.typography.titleMedium.tabularNumbers())
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { navigate(Screen(Page.EDIT_BUNDLE, id)) }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Edit, null)
                Text("编辑", Modifier.padding(start = 8.dp))
            }
            FilledTonalButton(onClick = { history(RecordKind.BUNDLE, id) }, shapes = ButtonDefaults.shapes()) { Text("修改历史") }
            FilledTonalButton(onClick = { navigate(Screen(Page.EDIT_BUNDLE, related = id)) }, shapes = ButtonDefaults.shapes()) { Text("登记续购") }
        }
        FormGroup {
            DetailLine("付款日期", dateText(bundle.paidDay))
            DetailLine("服务区间", bundlePeriodText(bundle))
            if (bundle.archived) DetailLine("状态", "已归档")
        }
        if (otherPurchases.isNotEmpty()) SettingsGroup("其他购买") {
            otherPurchases.forEachIndexed { index, purchase ->
                SegmentedListItem(onClick = { navigate(Screen(Page.BUNDLE, purchase.id)) }, shapes = ListItemDefaults.segmentedShapes(index, otherPurchases.size),
                    supportingContent = { Text(bundlePeriodText(purchase)) }) { DetailLine(dateText(purchase.paidDay), moneyText(purchase.total)) }
            }
        }
        SettingsGroup("子订阅分摊") {
            if (payments.isEmpty()) Text("尚未关联子订阅", color = MaterialTheme.colorScheme.onSurfaceVariant)
            payments.forEachIndexed { index, payment ->
                val subscription = state.subscriptions.getValue(payment.subscriptionId)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val stackAction = maxWidth < 344.dp * LocalDensity.current.fontScale
                    val paymentAction: @Composable () -> Unit = {
                        OutlinedButton(onClick = { navigate(Screen(Page.PAYMENT, payment.id)) }, shapes = ButtonDefaults.shapes()) { Text("付费详情") }
                    }
                    SegmentedListItem(onClick = { navigate(Screen(Page.SUBSCRIPTION, subscription.id)) },
                        shapes = ListItemDefaults.segmentedShapes(index, payments.size),
                        leadingContent = { SubscriptionAvatar(subscription) },
                        supportingContent = {
                            Column {
                                payment.amount?.let { Text(moneyText(it)) }
                                val actualEnd = Billing.effectiveEnd(subscription, payment, state.payments.values)
                                if (payment.lifetime) Text("终身权益")
                                Text(servicePeriodText(payment.startDay, actualEnd))
                                if (stackAction) paymentAction()
                            }
                        }, trailingContent = if (stackAction) null else paymentAction) { Text(subscription.name) }
                }
            }
        }
        SettingsGroup("管理") {
            val archiveLabel = if (bundle.archived) "取消归档" else "归档"
            ManagementAction(archiveLabel, ImageVector.vectorResource(if (bundle.archived) R.drawable.ic_unarchive else R.drawable.ic_archive),
                0, 2, !actions.busy) {
                val archive = !bundle.archived
                val message = if (archive) "已归档联合会员" else "已取消归档联合会员"
                actions.updateWithUndo("$archiveLabel ${bundle.name}", message) { current ->
                    val entry = requireNotNull(current.bundles[id]) { "找不到联合会员" }
                    current.copy(bundles = current.bundles + (id to entry.copy(archived = archive)))
                }
            }
            ManagementAction("删除", Icons.Rounded.Delete, 1, 2, !actions.busy, destructive = true) {
                deletionStamp = fingerprint(Json.encodeToString(state))
            }
        }
    }
    if (deletionStamp != null) {
        val preview = remember(state, deletionStamp) {
            if (fingerprint(Json.encodeToString(state)) == deletionStamp)
                state.previewBundleChange(id) { Billing.removeBundle(it, id) } else null
        }
        if (preview == null) {
            LaunchedEffect(deletionStamp) { deletionStamp = null; actions.tell("账本已更新，请重新预览") }
            return
        }
        val linked = preview.affectedPaymentIds.mapNotNull(state.payments::get).filter { it.upgrade != null }
        val retained = if (linked.isEmpty()) "" else "\n相关升级继续生效 · " + linked.joinToString("、") {
            "${it.planName}（${dateText(it.startDay)}）"
        }
        ConfirmDialog(
            title = "删除联合会员",
            message = "删除「${bundle.name}」后，账本保留全部 ${otherPurchases.size + 1} 次购买的实付、待分摊余额和子订阅的付费记录。$retained",
            confirm = "删除",
            dismiss = { deletionStamp = null },
            destructive = true,
        ) {
            deletionStamp = null
            actions.updateWithUndo("删除联合会员 ${bundle.name}", "已删除联合会员", done = back, transform = preview::applyTo)
        }
    }
}

private enum class MemberDates { ORIGINAL, CONTINUE, BUNDLE, MANUAL }

@Serializable
private data class BundleMemberDraft(
    val id: String,
    val existing: Boolean,
    val name: String,
    val startDay: Long,
    val endDay: Long?,
    val weight: String = "",
    val fixed: String = "",
    val duration: String? = null,
    val category: String = "",
    val previousWeight: Money? = null,
    val previousFixed: Money? = null,
    val lifetime: Boolean = false,
    val automaticWeight: Boolean = false,
    val dates: MemberDates = MemberDates.ORIGINAL,
)

private val memberDraftSaver = listSaver<List<BundleMemberDraft>, String>(
    save = { drafts -> drafts.map { draft ->
        Json.encodeToString(draft.copy(
            name = draft.name.takeUnless { credentialFieldWarning(it, "子订阅名称") != null }.orEmpty(),
            category = draft.category.takeUnless { credentialFieldWarning(it, "分类") != null }.orEmpty(),
        ))
    } },
    restore = { saved -> saved.map { Json.decodeFromString<BundleMemberDraft>(it) } },
)

@Composable
internal fun BundleForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit, renewFrom: String = "", onRenewed: (String) -> Unit = {}) {
    val existing = state.bundles[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到联合会员")
    val renewalSource = state.bundles[renewFrom]
    val relationship = renewalSource?.relationshipId ?: renewalSource?.id
    val renewed = latestBundlePurchase(state, relationship)
    if (renewFrom.isNotEmpty() && renewed == null) return EmptyPage("找不到待续购的联合会员")
    val purchaseId = rememberSaveable(id, renewFrom) { existing?.id ?: newId() }
    val today = state.businessToday()
    val compiled = (actions.store.repositoryStatus.collectAsStateWithLifecycle().value as? RepositoryState.Ready)?.ledger
        ?: return EmptyPage("账本正在加载")
    val queries = remember(compiled) { LedgerQueries(compiled) }
    val renewalDrafts = remember(queries, renewed, today) { renewalMemberDrafts(state, renewed, today, queries) }
    val defaultStart = existing?.startDay ?: renewalDrafts?.minOfOrNull(BundleMemberDraft::startDay) ?: today
    val defaultEnd = existing?.endDay ?: renewalDrafts?.mapNotNull(BundleMemberDraft::endDay)?.maxOrNull() ?: Billing.advance(defaultStart, CycleUnit.MONTH, 1)
    var name by rememberLedgerText(id, renewFrom) { existing?.name ?: renewed?.name.orEmpty() }
    var paid by rememberSaveable(id) { mutableStateOf(existing?.paidDay ?: today) }
    val pricingState = remember(compiled, paid) { ScreenLedgerProjection(compiled, paid).state() }
    var start by rememberSaveable(id, renewFrom) { mutableStateOf(defaultStart) }
    var end by rememberSaveable(id, renewFrom) { mutableStateOf(defaultEnd) }
    var amount by rememberSaveable(id) { mutableStateOf(existing?.total?.amount.orEmpty()) }
    var currency by rememberSaveable(id, renewFrom) { mutableStateOf(existing?.total?.currency ?: renewed?.total?.currency ?: state.fx.baseCurrency) }
    var base by rememberSaveable(id) {
        mutableStateOf(existing?.total?.takeIf { it.currency != state.fx.baseCurrency }?.let(state.fx::inputBase).orEmpty())
    }
    var choosing by rememberSaveable(id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    var rule by rememberSaveable(id, renewFrom) { mutableStateOf(existing?.allocationRule ?: renewed?.allocationRule ?: AllocationRule.COMPLETE_PRICES) }
    var drafts by rememberSaveable(id, renewFrom, stateSaver = memberDraftSaver) {
        mutableStateOf(renewalDrafts ?: initialBundleDrafts(state, existing))
    }
    val candidates = state.subscriptions.values.filter { sub ->
        sub.status != SubscriptionStatus.ARCHIVED && drafts.none { it.id == sub.id }
    }.sortedBy(Subscription::name)
    val nameError = "请输入联合会员名称".takeIf { name.isBlank() }
    val amountError = if (amount.isBlank()) "请输入实付总额" else inputError {
        state.money(amount, currency, base, existing?.total)
    }
    val allLifetime = drafts.isNotEmpty() && drafts.all(BundleMemberDraft::lifetime)
    val periodError = "到期日必须晚于服务起始日".takeIf { !allLifetime && end <= start }
    val memberErrors = remember(state, drafts, rule) { drafts.associate { it.id to it.fieldErrors(state, rule) } }
    val previousMembers = remember(state.payments, id) { state.payments.values.filter { it.bundleId == id }.associateBy(Payment::subscriptionId) }
    val (allocation, allocationError) = remember(state, pricingState, drafts, amount, currency, base, existing, amountError, memberErrors, rule) {
        var preview: BundleAllocation? = null
        val error = when {
            drafts.isEmpty() -> "请添加子订阅"
            amountError != null || memberErrors.values.any { it.isNotEmpty() } -> null
            else -> inputError {
                val total = state.money(amount, currency, base, existing?.total)
                val result = Billing.allocateBundle(total, drafts.map { it.part(state, pricingState, rule) }, rule)
                val retained = drafts.mapTo(mutableSetOf(), BundleMemberDraft::id)
                for ((memberId, payment) in previousMembers) {
                    require(memberId in retained || payment.refund?.amount?.toBigDecimal()?.signum() != 1) {
                        "请先核对并移除「${state.subscriptions.getValue(memberId).name}」的退款，再移除这项权益"
                    }
                }
                for ((index, draft) in drafts.withIndex()) {
                    val previous = previousMembers[draft.id] ?: continue
                    val share = result.amounts[index]
                    if (previous.amount != share) Billing.requireRefundPrincipal(share, previous.refund, Billing.refundExcess(share, previous.refund))
                }
                preview = result
            }
        }
        preview to error
    }
    var attempts by rememberSaveable(id) { mutableIntStateOf(0) }
    val submitted = attempts > 0
    val errors = rememberFormErrors(id)
    val memberSnapshot = remember(drafts) { fingerprint(Json.encodeToString(drafts)) }
    GuardFormBack(id, actions.busy, back, name, paid, start, end, amount, currency, base, memberSnapshot, rule)
    val refundExcesses = mutableMapOf<String, String>()
    val changes = buildList {
        if (existing == null || allocation == null) return@buildList
        if (rule != existing.allocationRule) add("分摊方式 · ${allocationRuleText(rule)}")
        for ((index, draft) in drafts.withIndex()) {
            val previous = previousMembers[draft.id]
            val share = allocation.amounts[index]
            if (previous != null && previous.amount == share) continue
            val old = if (previous == null) "新增" else previous.amount?.let(::moneyText) ?: "待确定"
            add("${draft.name} · $old → ${share?.let(::moneyText) ?: "待确定"}")
            Billing.refundExcess(share, previous?.refund)?.let { excess ->
                refundExcesses[draft.id] = excess
                add("退款折算后多出 ${displayAmount(state.fx.display(excess.toBigDecimal()), state.fx.baseCurrency)}")
            }
        }
        for (removed in previousMembers.keys - drafts.map(BundleMemberDraft::id).toSet()) {
            add("移除 · ${state.subscriptions.getValue(removed).name}")
        }
    }
    val review = actions.formReviews[purchaseId]
    var awaitingReview by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(awaitingReview, review) {
        if (awaitingReview && review == null) { awaitingReview = false; actions.tell("请重新预览联合会员变更") }
    }
    fun prepare(): PlanChangePreview {
        val bundle = Bundle(purchaseId, name.trim(), state.money(amount, currency, base, existing?.total),
            paid, start, end.takeUnless { allLifetime }, existing?.archived ?: false, rule, existing?.relationshipId ?: relationship)
        val draftParts = drafts.map { it.part(state, pricingState, rule) }
        val choices = draftParts.map(BundlePart::subscription).filter { it.id !in state.subscriptions && it.category.isNotBlank() }
            .associateBy(Subscription::category).mapValues { (name, _) ->
                state.categories.values.firstOrNull { it.name == name } ?: SubscriptionCategory(newId(), name)
            }
        val parts = draftParts.map { part ->
            val sub = part.subscription
            val choice = choices[sub.category]
            if (sub.id in state.subscriptions || choice == null) part else part.copy(subscription = sub.copy(categoryId = choice.id))
        }
        val linked = drafts.filter(BundleMemberDraft::existing).map(BundleMemberDraft::id)
        val reviewedAllocation = allocation
        return state.previewBundleChange(purchaseId, parts.mapTo(mutableSetOf()) { it.subscription.id }) { current ->
            val currentMembers = current.payments.values.filter { it.bundleId == purchaseId }.associateBy(Payment::subscriptionId)
            require(current.bundles[purchaseId] == existing && currentMembers == previousMembers) { "联合会员已更新，请重新打开" }
            require(linked.all(current.subscriptions::containsKey)) { "关联的订阅已变更，请重新选择" }
            val currentParts = parts.map { part -> part.copy(subscription = current.subscriptions[part.subscription.id] ?: part.subscription) }
            require(Billing.allocateBundle(bundle.total, currentParts, bundle.allocationRule) == reviewedAllocation) { "分摊金额已变化，请重新核对" }
            Billing.saveBundle(current.applyFormCategories(state, choices.values), bundle, currentParts, refundExcesses)
        }
    }
    suspend fun save(prepared: PreparedScreenChange, confirmed: Boolean = false) {
        actions.savePrepared(prepared, confirmed) {
            if (renewFrom.isNotEmpty()) onRenewed(purchaseId) else back()
        }
    }

    fun changePeriod(from: Long, until: Long) {
        drafts = drafts.map { member ->
            when (member.dates) {
                MemberDates.CONTINUE -> member.followPeriod(queries, from, until)
                MemberDates.BUNDLE -> member.copy(startDay = from, endDay = until)
                MemberDates.MANUAL -> member
                MemberDates.ORIGINAL -> member.copy(
                    startDay = if (member.startDay == start) from else member.startDay,
                    endDay = if (!member.lifetime && member.endDay == end) until else member.endDay,
                )
            }
        }
        start = from
        end = until
    }

    ScrollPage {
        FormGroup {
            TextField("联合会员名称", name, { name = it }, error = nameError.takeIf { submitted },
                modifier = errors.field("name").initialEditorFocus(existing == null && renewed == null))
            MoneyFields("实付总额", amount, { amount = it; base = "" }, currency, { currency = it; base = "" },
                base, { base = it }, error = amountError.takeIf { submitted }, modifier = errors.field("total"))
            DateField("付款日期", paid) { paid = it }
        }
        FormGroup("服务区间") {
            DateField("服务起始日", start) { changePeriod(it, end) }
            if (!allLifetime) DateField("到期日", end, periodError.takeIf { submitted }, errors.field("end")) { changePeriod(start, it) }
        }
        Section("子订阅分摊")
        val choices = AllocationRule.entries.filter { it != AllocationRule.KNOWN_PRICES || existing?.allocationRule == it }
        SelectField("剩余金额分摊方式", rule, choices, ::allocationRuleText) { rule = it }
        for ((index, draft) in drafts.withIndex()) {
            val share = allocation?.let { it.amounts[index]?.let(::moneyText) ?: "待确定" }
            key(draft.id) {
                val issues = if (submitted) memberErrors.getValue(draft.id) else emptyMap()
                val categories = remember(state.categories) { state.categories.values.map(SubscriptionCategory::name).sorted() }
                val displayed = if (draft.automaticWeight) draft.copy(weight = draft.derivedWeight(pricingState)?.let(state.fx::inputBase).orEmpty()) else draft
                val continuation = remember(queries, draft.id, start) {
                    if (draft.existing && draft.id !in previousMembers) queries.bundleMemberStart(LedgerId(draft.id), start).takeIf { it > start }
                    else null
                }
                MemberForm(displayed, categories, state.fx.baseCurrency, share, rule, !draft.existing || drafts.size == 1,
                    allowTypeChange = previousMembers[draft.id]?.refund == null,
                    issues, errors, attempts.takeIf { issues.isNotEmpty() },
                    continuation, { follow ->
                        drafts = drafts.map {
                            if (it.id != draft.id) it
                            else if (follow) it.followPeriod(queries, start, end)
                            else it.copy(startDay = start, endDay = end, duration = null, dates = MemberDates.BUNDLE)
                        }
                    },
                    { updated ->
                        val manual = updated.startDay != draft.startDay || updated.endDay != draft.endDay ||
                            updated.lifetime != draft.lifetime || updated.duration != draft.duration
                        drafts = drafts.map {
                            if (it.id != draft.id) it else if (manual) updated.copy(dates = MemberDates.MANUAL) else updated
                        }
                    }) {
                    drafts = drafts.filterNot { it.id == draft.id }
                }
            }
        }
        allocation?.let {
            DetailLine("待分摊", displayAmount(state.fx.display(it.unallocated), state.fx.baseCurrency))
        }
        Column(errors.field("allocation"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            allocationError?.takeIf { submitted || drafts.isNotEmpty() }?.let { SubscriptionFieldError(it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { focus.clearFocus(); choosing = true }, shapes = ButtonDefaults.shapes(), enabled = candidates.isNotEmpty() && !actions.busy) {
                    Text("关联已有订阅")
                }
                OutlinedButton(onClick = {
                    drafts = drafts + BundleMemberDraft(newId(), false, "", start, end)
                }, shapes = ButtonDefaults.shapes(), enabled = !actions.busy) {
                    Icon(Icons.Rounded.Add, null)
                    Text("新建子订阅", Modifier.padding(start = 6.dp))
                }
            }
        }
        BindFormSave {
            attempts++
            val firstError = when {
                nameError != null -> "name"
                amountError != null -> "total"
                periodError != null -> "end"
                else -> memberErrors.entries.firstNotNullOfOrNull { (member, issues) ->
                    issues.keys.firstOrNull()?.let { "$member/$it" }
                } ?: "allocation".takeIf { allocationError != null }
            }
            if (firstError != null) {
                errors.reveal(firstError)
                return@BindFormSave
            }
            var preview: PlanChangePreview? = null
            val failure = inputError { preview = prepare() }
            if (failure != null) actions.tell(failure) else actions.run {
                val draft = requireNotNull(preview)
                val description = if (existing == null) "新建联合会员" else "编辑联合会员"
                val prepared = actions.store.prepareScreen("$description ${name.trim()}", transform = draft::applyTo)
                if (prepared == null) { back(); return@run }
                if (changes.isEmpty() && !draft.requiresReview && prepared.preview.warnings.isEmpty()) save(prepared)
                else {
                    val details = buildList {
                        addAll(changes)
                        for (paymentId in draft.affectedPaymentIds) {
                            val old = draft.before.payments[paymentId] ?: continue
                            val updated = draft.after.payments[paymentId] ?: continue
                            if (old.upgrade != null && updated.upgrade == null) add("「${old.planName}」保留为独立服务记录，原套餐抵扣转入修改历史。")
                        }
                        if (draft.requiresReview) add(prepared.describeEntries(draft.affectedPaymentIds))
                        addAll(prepared.preview.warnings.map { it.message })
                    }.filter(String::isNotBlank).joinToString("\n")
                    actions.formReviews[purchaseId] = prepared to details
                    awaitingReview = true
                }
            }
        }
    }
    review?.let { (prepared, details) ->
        ConfirmDialog("确认调整分摊", details, "确认分摊", { awaitingReview = false; actions.formReviews.remove(purchaseId) }) {
            awaitingReview = false
            actions.formReviews.remove(purchaseId)
            actions.run { save(prepared, true) }
        }
    }
    if (choosing) {
        SubscriptionPicker("关联已有订阅", candidates, dismiss = { choosing = false }) { sub ->
            val original = initialBundleDrafts(state, existing).firstOrNull { it.id == sub.id }
            drafts = drafts + (original ?: BundleMemberDraft(sub.id, true, sub.name, start, end, automaticWeight = true)
                .followPeriod(queries, start, end))
            choosing = false
        }
    }
}

@Composable
internal fun SubscriptionPicker(title: String, candidates: List<Subscription>, dismiss: () -> Unit, select: (Subscription) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query, candidates) {
        val text = query.trim()
        candidates.filter { it.name.contains(text, true) || it.category.contains(text, true) }
    }
    LedgerSheet(onDismiss = dismiss) { close ->
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item(key = "title") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                    IconButton(onClick = { close(dismiss) }) { Icon(Icons.Rounded.Close, "关闭订阅选择") }
                }
            }
            item(key = "search") {
                LedgerSearchField(query, { query = it }, "搜索名称或分类", Modifier.fillMaxWidth())
            }
            if (matches.isEmpty()) item(key = "empty") {
                Text("没有匹配的订阅", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(matches, key = Subscription::id) { sub ->
                ListItem(onClick = { close { select(sub) } }, leadingContent = { SubscriptionAvatar(sub) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    supportingContent = if (sub.category.isBlank()) null else ({ Text(sub.category) })) { Text(sub.name) }
            }
        }
    }
}

@Composable
private fun MemberForm(draft: BundleMemberDraft, categories: List<String>, currency: String, share: String?, rule: AllocationRule, initiallyExpanded: Boolean,
                       allowTypeChange: Boolean,
                       issues: Map<String, String>, errors: FormErrors, invalidAttempt: Int?,
                       continuation: Long?, setContinuation: (Boolean) -> Unit,
                       change: (BundleMemberDraft) -> Unit, remove: () -> Unit) {
    var expanded by rememberSaveable(draft.id) { mutableStateOf(initiallyExpanded) }
    var lastExpansion by rememberSaveable(draft.id) { mutableIntStateOf(0) }
    val open = expanded || (invalidAttempt != null && invalidAttempt > lastExpansion)
    if (invalidAttempt != null && invalidAttempt > lastExpansion) {
        SideEffect {
            expanded = true
            lastExpansion = invalidAttempt
        }
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            ListItem(
                supportingContent = if (!open) ({
                    val until = if (draft.duration == null) draft.endDay else draft.durationEnd()
                    Column {
                        if (until != null) Text(servicePeriodText(draft.startDay, until))
                        if (share != null) Text("分摊金额 · $share")
                    }
                }) else null,
                trailingContent = { DisclosureArrow(open) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.semantics { stateDescription = if (open) "已展开" else "已收起" }
                    .clickable(onClickLabel = if (open) "收起分摊设置" else "展开分摊设置") { expanded = !open },
            ) { Text(draft.name.ifBlank { "新建子订阅" }) }
            RevealSection(open) {
                val ready = transition.currentState == EnterExitState.Visible && !transition.isRunning && open
                val field: @Composable (String) -> Modifier = { name -> errors.field("${draft.id}/$name", ready) }
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!draft.existing) {
                        TextField("子订阅名称", draft.name, { change(draft.copy(name = it)) },
                            error = issues["name"], modifier = field("name"))
                        SubscriptionCategoryField(draft.category, categories) { change(draft.copy(category = it)) }
                    }
                    issues["member"]?.let { Text(it, field("member"), color = MaterialTheme.colorScheme.error) }
                    if (continuation != null && !draft.lifetime) {
                        val following = draft.startDay == continuation && draft.dates != MemberDates.MANUAL
                        FilterChip(following, { setContinuation(!following) }, label = { Text("接续已有权益 · ${dateText(continuation)}") })
                    }
                    DateField("服务起始日", draft.startDay) { change(draft.copy(startDay = it)) }
                    FilterChip(draft.lifetime, onClick = {
                        val end = if (draft.lifetime) Billing.advance(draft.startDay, CycleUnit.MONTH, 1) else null
                        change(draft.copy(lifetime = !draft.lifetime, endDay = end, duration = null))
                    }, enabled = allowTypeChange, label = { Text("终身权益") })
                    if (draft.lifetime) {
                        LifetimeEndField(draft.endDay, issues["period"], field("period")) { change(draft.copy(endDay = it)) }
                    } else {
                        ConnectedChoices(listOf(false, true), draft.duration != null, { if (it) "按天数" else "到期日" }) { byDuration ->
                            if (byDuration) change(draft.copy(duration = draft.duration ?: draft.endDay?.let { (it - draft.startDay).toString() }.orEmpty()))
                            else change(draft.copy(endDay = draft.durationEnd() ?: draft.endDay, duration = null))
                        }
                        if (draft.duration == null) {
                            DateField("到期日", draft.endDay, issues["period"], field("period")) { change(draft.copy(endDay = it)) }
                        } else {
                            TextField("权益天数", draft.duration, { change(draft.copy(duration = it)) }, KeyboardType.Number,
                                error = issues["period"], modifier = field("period"))
                            draft.durationEnd()?.let { DetailLine("到期日", dateText(it)) }
                        }
                    }
                    if (rule != AllocationRule.EQUAL) {
                        TextField("本次服务标准价（$currency）", draft.weight, { change(draft.copy(weight = it, automaticWeight = false)) }, KeyboardType.Decimal,
                            error = issues["weight"], modifier = field("weight"))
                    }
                    TextField("手填分摊（$currency）", draft.fixed, { change(draft.copy(fixed = it)) }, KeyboardType.Decimal,
                        error = issues["fixed"], modifier = field("fixed"), imeAction = ImeAction.Done)
                    FilterChip(
                        selected = draft.fixed.toBigDecimalOrNull()?.signum() == 0,
                        onClick = { change(draft.copy(fixed = if (draft.fixed.toBigDecimalOrNull()?.signum() == 0) "" else "0")) },
                        label = { Text("赠送（零分摊）") },
                    )
                    share?.let { DetailLine("分摊金额", it) }
                    TextButton(onClick = remove, modifier = Modifier.align(Alignment.End)) { Text("移除") }
                }
            }
        }
    }
}

private fun BundleMemberDraft.fieldErrors(state: LedgerState, rule: AllocationRule): Map<String, String> = buildMap {
    if (!existing && name.isBlank()) put("name", "请输入子订阅名称")
    if (existing && id !in state.subscriptions) put("member", "找不到子订阅 $name")
    if (duration != null && durationEnd() == null) put("period", "请输入有效的权益天数")
    if (duration == null && !validBundleMemberEnd(startDay, endDay, lifetime)) {
        put("period", if (lifetime) "权益结束日须在开始日当天或之后" else "子订阅到期日必须晚于服务起始日")
    }
    fun checkAmount(field: String, label: String, value: String, previous: Money?) {
        inputError { state.memberAmount(value, previous) }?.let { put(field, "$label：$it") }
    }
    if (rule != AllocationRule.EQUAL && !automaticWeight) checkAmount("weight", "标准价", weight, previousWeight)
    checkAmount("fixed", "手填分摊金额", fixed, previousFixed)
}

private fun BundleMemberDraft.durationEnd(): Long? {
    val days = duration?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    return (startDay + days).takeIf { it <= LocalDate.MAX.toEpochDay() }
}

internal fun allocationRuleText(rule: AllocationRule): String = when (rule) {
    AllocationRule.COMPLETE_PRICES -> "按完整标准价比例"
    AllocationRule.EQUAL -> "平均分摊"
    AllocationRule.KNOWN_PRICES -> "按已有标准价比例（旧规则）"
}

private fun LedgerState.memberAmount(input: String, previous: Money?): Money? {
    if (input.isBlank()) return null
    if (previous != null && input.trim() == fx.inputBase(previous)) return previous
    return money(input, fx.baseCurrency, null)
}

private fun BundleMemberDraft.derivedWeight(pricingState: LedgerState): Money? {
    if (lifetime) return null
    val subscription = pricingState.subscriptions[id] ?: return null
    val end = if (duration == null) endDay else durationEnd()
    return Billing.standardBundleWeight(subscription, startDay, end)
}

private fun BundleMemberDraft.part(state: LedgerState, pricingState: LedgerState, rule: AllocationRule): BundlePart {
    val end = if (duration == null) endDay else requireNotNull(durationEnd()) { "请输入有效的权益天数" }
    require(validBundleMemberEnd(startDay, end, lifetime)) { "请核对子订阅的服务日期" }
    val sub = if (existing) requireNotNull(state.subscriptions[id]) { "找不到子订阅 $name" }
        else Subscription(id, name.trim(), if (state.categories.values.any { it.name == category }) category else category.trim(), startDay, TrackingMode.MANUAL)
    val memberWeight = if (automaticWeight) derivedWeight(pricingState)
        else if (rule == AllocationRule.EQUAL) previousWeight else state.memberAmount(weight, previousWeight)
    return BundlePart(sub, startDay, end, memberWeight, state.memberAmount(fixed, previousFixed), lifetime)
}

private fun validBundleMemberEnd(start: Long, end: Long?, lifetime: Boolean): Boolean =
    if (lifetime) end == null || end >= start else end != null && end > start

private fun bundlePeriodText(bundle: Bundle): String = bundle.endDay?.let { servicePeriodText(bundle.startDay, it) }
    ?: "终身权益 · ${dateText(bundle.startDay)} 开始"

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
            lifetime = payment.lifetime,
        )
    }.sortedBy(BundleMemberDraft::name)
}

internal fun nextBundleEnd(previousStart: Long, previousEnd: Long?, start: Long): Long {
    val end = previousEnd ?: return Billing.advance(start, CycleUnit.MONTH, 1)
    if (start == previousStart || end <= previousStart) return end
    val term = inferredTerm(LocalDate.ofEpochDay(previousStart), LocalDate.ofEpochDay(end))
    return Billing.suggestedEnd(previousStart, term.unit, term.count, start)
}

private fun BundleMemberDraft.followPeriod(queries: LedgerQueries, start: Long, end: Long): BundleMemberDraft {
    val from = queries.bundleMemberStart(LedgerId(id), start)
    return copy(startDay = from, endDay = nextBundleEnd(start, end, from), duration = null, dates = MemberDates.CONTINUE)
}

private fun latestBundlePurchase(state: LedgerState, relationship: String?): Bundle? {
    if (relationship == null) return null
    return state.bundles.values.filter { purchase -> (purchase.relationshipId ?: purchase.id) == relationship }
        .maxWithOrNull(compareBy(Bundle::paidDay, Bundle::startDay))
}

private fun renewalMemberDrafts(state: LedgerState, purchase: Bundle?, today: Long, queries: LedgerQueries): List<BundleMemberDraft>? {
    if (purchase == null) return null
    return initialBundleDrafts(state, purchase).filterNot(BundleMemberDraft::lifetime).map { previous ->
        val earliest = maxOf(today, requireNotNull(previous.endDay))
        val from = queries.bundleMemberStart(LedgerId(previous.id), earliest)
        previous.copy(startDay = from, endDay = nextBundleEnd(previous.startDay, previous.endDay, from),
            previousWeight = null, previousFixed = null, weight = "", fixed = "", automaticWeight = true)
    }
}

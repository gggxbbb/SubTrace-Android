package icu.gxb.subtrace.data

import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.UpgradeSource
import icu.gxb.subtrace.domain.availableFieldTemplates
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement

internal sealed interface UpgradeRevertChoice {
    data object KeepPayment : UpgradeRevertChoice
    data class UseSource(val paymentId: String?) : UpgradeRevertChoice
    data object RemovePayment : UpgradeRevertChoice
}

internal data class RevertUpgradeDependency(val payment: Payment, val sources: List<UpgradeSource>)

internal class RevertPreview(
    val revisionId: String,
    val description: String,
    val expectedHead: String?,
    internal val expectedDataset: String?,
    val changes: List<RecordDiff>,
    val preserved: List<String>,
    val dependencies: List<RevertUpgradeDependency>,
    val planEffects: List<PlanCostChange>,
    val blockedReason: String?,
    internal val writes: List<RecordedChange>,
    val categorySummary: String? = null,
    val credentialLocations: Set<String> = emptySet(),
    internal val journalPreview: icu.gxb.subtrace.data.eventlog.LedgerPreview? = null,
) {
    val canApply: Boolean get() = blockedReason == null && changes.isNotEmpty()
}

private typealias Records = Map<RecordRef, JsonObject>
private const val EXISTENCE = "*"

private fun JsonObject?.string(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull

// 分类改名只改变名称投影。订阅的分类归属由两端都具备的稳定标识判定。
private fun changedFields(ref: RecordRef, old: JsonObject?, new: JsonObject?): Set<String> {
    if (old == new) return emptySet()
    if (old == null || new == null) return setOf(EXISTENCE)
    val fields = (old.keys + new.keys).filterTo(mutableSetOf()) { old[it] != new[it] }
    if (ref.kind == RecordKind.SUBSCRIPTION) {
        fields.remove("category")
        fields.remove("categoryId")
        val oldId = old.string("categoryId")
        val newId = new.string("categoryId")
        val moved = if (oldId != null && newId != null) oldId != newId else old.string("category") != new.string("category")
        if (moved) fields += "categoryId"
    }
    return fields
}

private fun laterEdits(after: Records, refs: Set<RecordRef>, later: List<RecordedRevision>): Map<RecordRef, Set<String>> {
    val last = after.filterKeys { it in refs }.toMutableMap()
    val touched = mutableMapOf<RecordRef, MutableSet<String>>()
    for (revision in later) for ((ref, next) in revision.changes) {
        if (ref !in refs) continue
        val fields = changedFields(ref, last[ref], next)
        if (fields.isNotEmpty()) touched.getOrPut(ref) { mutableSetOf() } += fields
        if (next == null) last.remove(ref) else last[ref] = next
    }
    return touched
}

private fun preservedMessage(ref: RecordRef, payload: JsonObject?, fields: Set<String>): String {
    val title = payload.string("name") ?: payload.string("planName") ?: payload.string("currency") ?: when (ref.kind) {
        RecordKind.SUBSCRIPTION -> "订阅"
        RecordKind.PAYMENT -> "服务记录"
        RecordKind.CATEGORY -> "分类"
        RecordKind.FIELD_TEMPLATE -> "字段模板"
        RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT -> "联合会员"
        RecordKind.FX_SETTINGS -> "汇率设置"
        RecordKind.RATE -> "汇率"
    }
    return when {
        payload == null -> "${title}已在后续操作中移除"
        "categoryId" in fields -> "${title}保留在「${payload.string("category").orEmpty().ifBlank { "未分类" }}」"
        else -> "保留「${title}」的后续修改"
    }
}

private fun MutableMap<RecordRef, JsonObject>.undoChange(
    ref: RecordRef, before: JsonObject?, after: JsonObject?, touched: Set<String>, preserved: MutableList<String>,
) {
    val current = this[ref]
    if (before == null || after == null || current == null || EXISTENCE in touched) {
        if (current != after || touched.isNotEmpty()) {
            preserved += preservedMessage(ref, current, touched)
        } else if (before == null) remove(ref) else put(ref, before)
        return
    }

    val fields = changedFields(ref, before, after)
    val protected = fields.intersect(touched + changedFields(ref, after, current))
    if (protected.isNotEmpty()) preserved += preservedMessage(ref, current, protected)
    val restore = fields - protected
    if (restore.isEmpty()) return
    val values = current.toMutableMap()
    for (key in if ("categoryId" in restore) restore + "category" else restore) {
        val value = before[key]
        if (value == null) values.remove(key) else values[key] = value
    }
    put(ref, JsonObject(values))
}

private fun MutableMap<RecordRef, JsonObject>.keepUsedRecords(current: Records, preserved: MutableList<String>) {
    fun keep(ref: RecordRef, reason: String) {
        if (ref in this) return
        val payload = current[ref] ?: return
        put(ref, payload)
        preserved += "保留「${payload.string("name").orEmpty()}」：$reason"
    }
    val payments = filterKeys { it.kind == RecordKind.PAYMENT }.values
    for (payment in payments) {
        payment.string("subscriptionId")?.let { keep(RecordRef(RecordKind.SUBSCRIPTION, it), "仍有服务记录") }
    }
    val members = filterKeys { it.kind == RecordKind.SUBSCRIPTION }
    for ((ref, member) in members) {
        val id = member.string("categoryId") ?: continue
        val categoryRef = RecordRef(RecordKind.CATEGORY, id)
        keep(categoryRef, "仍有订阅属于此分类")
        val name = this[categoryRef]?.get("name")
        if (name != null) {
            if (member["category"] != name) put(ref, JsonObject(member + ("category" to name)))
        } else {
            val original = current[ref]
            val fallback = original?.filterKeys { it == "category" || it == "categoryId" }.orEmpty()
            put(ref, JsonObject(member - setOf("category", "categoryId") + fallback))
            preserved += "「${member.string("name")}」的原分类已移除，保留当前归属"
        }
    }
    keepReferencedFieldTemplates(current) { name -> preserved += "保留「$name」：仍有订阅使用其中的字段" }
}

private fun MutableMap<RecordRef, JsonObject>.keepOccupiedCategoryNames(current: Records, preserved: MutableList<String>) {
    // 已用名称归属于后来创建或改名的分类。撤销较早的操作时保留当前分类身份。
    while (true) {
        val collisions = entries.filter { it.key.kind == RecordKind.CATEGORY }
            .groupBy { it.value.string("name") }.filterValues { it.size > 1 }
        if (collisions.isEmpty()) return
        for ((name, rows) in collisions) for ((ref, payload) in rows) {
            val now = current[ref]
            if (now.string("name") == payload.string("name")) continue
            if (now == null) remove(ref) else put(ref, now)
            preserved += "分类名称「$name」已由另一分类使用，保留当前分类"
        }
    }
}

private fun movedMembers(changes: List<RecordedChange>, before: Records): List<RecordRef> {
    val members = mutableListOf<RecordRef>()
    for ((ref, after) in changes) {
        if (ref.kind == RecordKind.CATEGORY) continue
        if (ref.kind != RecordKind.SUBSCRIPTION) return emptyList()
        val fields = changedFields(ref, before[ref], after)
        if (fields.isEmpty()) continue
        if (fields != setOf("categoryId")) return emptyList()
        members += ref
    }
    return members
}

private fun categoryMoveSummary(members: List<RecordRef>, current: Records, target: Records): String {
    val changes = mutableListOf<String>()
    val preserved = mutableListOf<String>()
    for (member in members) {
        val next = target[member]
        val category = next.string("category").orEmpty().ifBlank { "未分类" }
        when {
            next == null -> preserved += "已移除"
            next.string("categoryId") == current[member].string("categoryId") -> preserved += "保留在$category"
            else -> changes += "将移回$category"
        }
    }
    if (changes.isEmpty()) return "这次移动已被后续修改取代"
    return (changes + preserved).groupingBy { it }.eachCount().entries.joinToString("，") { (label, count) -> "$count 项$label" }
}

private fun resolveUpgradeDependencies(
    target: LedgerState,
    resolutions: Map<String, UpgradeRevertChoice>,
    dependencies: MutableList<RevertUpgradeDependency>,
): LedgerState {
    val payments = target.payments.toMutableMap()
    val examined = mutableSetOf<String>()
    // 一次选择可以移除下一笔升级的来源。每次只处理当前断开的关联，保留其余有效关联。
    while (true) {
        var resolved = false
        val upgraded = payments.values.filter { it.upgrade != null }.sortedWith(compareBy(Payment::startDay, Payment::id))
        val periods = mutableMapOf<String, PlanPeriods>()
        for (payment in upgraded) {
            val upgrade = requireNotNull(payment.upgrade)
            val owner = requireNotNull(target.subscriptions[payment.subscriptionId]) { "请先处理仍引用该订阅的升级" }
            val options = periods.getOrPut(owner.id) { PlanPeriods(owner, payments.values) }.sources(payment.startDay, payment.id)
            if (options.any { it.paymentId == upgrade.sourcePaymentId }) continue
            require(examined.add(payment.id)) { "抵扣来源已被其他升级使用，请重新选择" }
            dependencies += RevertUpgradeDependency(payment, options)
            when (val choice = resolutions[payment.id] ?: UpgradeRevertChoice.KeepPayment) {
                UpgradeRevertChoice.KeepPayment -> payments[payment.id] = payment.copy(upgrade = null)
                UpgradeRevertChoice.RemovePayment -> payments.remove(payment.id)
                is UpgradeRevertChoice.UseSource -> {
                    val source = requireNotNull(options.singleOrNull { it.paymentId == choice.paymentId }) { "所选抵扣来源不再可用" }
                    payments[payment.id] = payment.copy(upgrade = upgrade.copy(sourcePaymentId = source.paymentId, previousPlan = source.planName))
                }
            }
            resolved = true
            break
        }
        if (!resolved) return target.copy(payments = payments)
    }
}

internal fun previewLedgerRevert(
    revision: RecordedRevision,
    rawBefore: Records,
    rawAfter: Records,
    rawCurrent: Records,
    later: List<RecordedRevision>,
    resolutions: Map<String, UpgradeRevertChoice>,
    expectedHead: String?,
    expectedDataset: String?,
): RevertPreview {
    val before = rawBefore.withCategoryIdentities()
    val after = rawAfter.withCategoryIdentities()
    val current = rawCurrent.withCategoryIdentities()
    val originalChanges = recordChanges(before, after)
    val touched = laterEdits(after, originalChanges.mapTo(mutableSetOf()) { it.record }, later)
    val preserved = mutableListOf<String>()
    val dependencies = mutableListOf<RevertUpgradeDependency>()
    val reversed = current.toMutableMap()
    for ((ref, value) in originalChanges) {
        reversed.undoChange(ref, before[ref], value, touched[ref].orEmpty(), preserved)
    }
    reversed.keepOccupiedCategoryNames(current, preserved)
    reversed.keepUsedRecords(current, preserved)
    val members = movedMembers(originalChanges, before)
    val summary = members.takeIf { it.isNotEmpty() }?.let { categoryMoveSummary(it, current, reversed) }
    if (members.isNotEmpty() && members.all { current[it].string("categoryId") == reversed[it].string("categoryId") }) {
        return RevertPreview(revision.id, revision.description, expectedHead, expectedDataset, emptyList(), preserved,
            emptyList(), emptyList(), null, emptyList(), summary)
    }
    val currentState = current.toState()
    val originalState = before.toState()
    val target = try {
        val next = resolveUpgradeDependencies(reversed.toState(), resolutions, dependencies)
        Billing.validate(next)
        Billing.validateEdits(currentState, next, originalState)
        next
    } catch (conflict: IllegalArgumentException) {
        return RevertPreview(revision.id, revision.description, expectedHead, expectedDataset, emptyList(), preserved,
            dependencies, emptyList(), conflict.message ?: "后续账目仍依赖这次操作，请先更正关联记录", emptyList())
    }
    // 保留旧版本中合法的原始字段，仅将依赖处理实际改过的付款写回快照。
    for (dependency in dependencies) {
        val id = dependency.payment.id
        val ref = RecordRef(RecordKind.PAYMENT, id)
        val payment = target.payments[id]
        if (payment == null) reversed.remove(ref) else {
            val value = reversed.getValue(ref).toMutableMap()
            val upgrade = payment.upgrade
            if (upgrade == null) value.remove("upgrade")
            else value["upgrade"] = ledgerJson.encodeToJsonElement<PlanUpgrade>(upgrade)
            reversed[ref] = JsonObject(value)
        }
    }
    val writes = recordChanges(current, reversed)
    return RevertPreview(revision.id, revision.description, expectedHead, expectedDataset, writes.diffs(current), preserved,
        dependencies, planCostChanges(currentState, target), null, writes, summary,
        credentialLocations(writes, current, target.availableFieldTemplates()) +
            credentialLocations(writes, current, originalState.availableFieldTemplates()))
}

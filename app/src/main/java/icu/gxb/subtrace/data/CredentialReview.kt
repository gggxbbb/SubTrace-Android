package icu.gxb.subtrace.data

import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.containsSuspectedCredential
import icu.gxb.subtrace.domain.domainFieldTemplate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

private val fieldTitles = mapOf(
    "name" to "名称", "category" to "分类", "planName" to "套餐名称", "previousPlan" to "原套餐名称",
    "note" to "备注", "apiTemplate" to "自定义汇率地址", "fieldValues" to "自定义字段",
    "fields" to "字段定义", "options" to "单选选项",
)

internal fun credentialLocations(
    changes: List<RecordedChange>,
    before: Map<RecordRef, JsonObject> = emptyMap(),
    templates: Map<String, FieldTemplate> = emptyMap(),
): Set<String> = buildSet {
    fun inspect(value: JsonElement, previous: JsonElement?, label: String) {
        if (value == previous) return
        when (value) {
            is JsonObject -> value.forEach { (key, child) ->
                inspect(child, (previous as? JsonObject)?.get(key), fieldTitles[key] ?: label)
            }
            is JsonArray -> value.forEachIndexed { index, child ->
                inspect(child, (previous as? JsonArray)?.getOrNull(index), label)
            }
            is JsonPrimitive -> if (value.isString && containsSuspectedCredential(value.content)) add(label)
        }
    }
    for (change in changes) {
        val after = change.after ?: continue
        val previous = before[change.record]
        inspect(after, previous, change.record.credentialArea())
        if (change.record.kind != RecordKind.SUBSCRIPTION) continue
        val entered = after["fieldValues"] as? JsonObject ?: continue
        val oldValues = previous?.get("fieldValues") as? JsonObject
        for ((templateId, values) in entered) {
            val fields = templates[templateId]?.fields.orEmpty().associateBy { it.id }
            val oldGroup = oldValues?.get(templateId) as? JsonObject
            for ((id, element) in values as JsonObject) {
                val field = fields[id] ?: continue
                val value = element as JsonPrimitive
                if (oldGroup?.get(id) == value || !containsSuspectedCredential(value.content, field.name)) continue
                val safeName = field.name.takeUnless { containsSuspectedCredential(it) }
                add(safeName?.let { "自定义字段 · $it" } ?: "自定义字段")
            }
        }
    }
}

private fun RecordRef.credentialArea(): String = when (kind) {
    RecordKind.FIELD_TEMPLATE -> "字段模板"
    RecordKind.SUBSCRIPTION -> "订阅"
    RecordKind.CATEGORY -> "分类"
    RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT -> "联合会员"
    RecordKind.PAYMENT -> "付费记录"
    RecordKind.RATE, RecordKind.FX_SETTINGS -> "汇率设置"
}

internal fun backupCredentialLocations(revisions: List<RecordedRevision>): Set<String> = buildSet {
    val templates = mutableMapOf(domainFieldTemplate.id to domainFieldTemplate)
    val subscriptions = mutableMapOf<RecordRef, JsonObject>()
    for (revision in revisions) {
        val changedTemplates = mutableSetOf<String>()
        val changedSubscriptions = mutableSetOf<RecordRef>()
        for (change in revision.changes) {
            val payload = change.after
            val id = change.record.id
            when (change.record.kind) {
                RecordKind.FIELD_TEMPLATE -> {
                    changedTemplates += id
                    if (payload != null) templates[id] = ledgerJson.decodeFromJsonElement<FieldTemplate>(payload)
                    else if (id == domainFieldTemplate.id) templates[id] = domainFieldTemplate
                    else templates.remove(id)
                }
                RecordKind.SUBSCRIPTION -> {
                    changedSubscriptions += change.record
                    if (payload == null) subscriptions.remove(change.record) else subscriptions[change.record] = payload
                }
                else -> Unit
            }
        }
        addAll(credentialLocations(revision.changes, templates = templates))
        if (changedTemplates.isNotEmpty()) {
            val existingValues = subscriptions.mapNotNull { (record, payload) ->
                val values = payload["fieldValues"] as? JsonObject
                if (record !in changedSubscriptions && values?.keys?.any { it in changedTemplates } == true) {
                    RecordedChange(record, payload)
                } else null
            }
            addAll(credentialLocations(existingValues, templates = templates))
        }
        if (containsSuspectedCredential(revision.description)) add("版本说明")
    }
}

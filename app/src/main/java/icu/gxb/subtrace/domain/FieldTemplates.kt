package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException

@Serializable
enum class FieldType { TEXT, LINK, NUMBER, DATE, BOOLEAN, CHOICE }

@Serializable
data class FieldDefinition(
    val id: String,
    val name: String,
    val type: FieldType,
    val required: Boolean = false,
    val retired: Boolean = false,
    val options: List<String> = emptyList(),
)

@Serializable
data class FieldTemplate(val id: String, val name: String, val fields: List<FieldDefinition> = emptyList())

internal val domainFieldTemplate = FieldTemplate("builtin:domain", "域名", listOf(
    FieldDefinition("registrar", "注册商", FieldType.TEXT),
    FieldDefinition("management-url", "管理链接", FieldType.LINK),
))

internal fun LedgerState.availableFieldTemplates(): Map<String, FieldTemplate> =
    mapOf(domainFieldTemplate.id to domainFieldTemplate) + fieldTemplates

internal fun LedgerState.saveFieldTemplate(template: FieldTemplate, previous: FieldTemplate?): LedgerState {
    require(availableFieldTemplates()[template.id] == previous) { "字段模板已修改，请重新打开" }
    val fields = template.fields.associateBy(FieldDefinition::id)
    for (old in previous?.fields.orEmpty()) {
        val field = requireNotNull(fields[old.id]) { "请停用已有字段以保留原值" }
        require(field.type == old.type) { "如需更换字段类型，请停用原字段并添加新字段" }
    }
    return copy(fieldTemplates = fieldTemplates + (template.id to template)).also(LedgerState::validateFieldTemplates)
}

internal fun LedgerState.validateFieldTemplates() {
    val templates = availableFieldTemplates()
    require(templates.all { (id, template) -> id.isNotBlank() && id == template.id && template.name.isNotBlank() } &&
        templates.values.map { it.name.lowercase() }.distinct().size == templates.size) { "字段模板名称或标识无效" }
    val definitions = templates.mapValues { (_, template) ->
        require(template.fields.all { it.id.isNotBlank() && it.name.isNotBlank() } &&
            template.fields.map(FieldDefinition::id).distinct().size == template.fields.size &&
            template.fields.filterNot(FieldDefinition::retired).map { it.name.lowercase() }.distinct().size ==
            template.fields.count { !it.retired }) { "字段名称或标识无效" }
        for (field in template.fields) {
            require(if (field.type == FieldType.CHOICE) {
                field.options.isNotEmpty() && field.options.none(String::isBlank) && field.options.distinct().size == field.options.size
            } else field.options.isEmpty()) { "请填写不同的单选选项" }
        }
        template.fields.associateBy(FieldDefinition::id)
    }
    for (subscription in subscriptions.values) {
        require(subscription.templateId == null || subscription.templateId in definitions) { "订阅引用的字段模板不存在" }
        for ((templateId, values) in subscription.fieldValues) {
            val fields = requireNotNull(definitions[templateId]) { "字段值引用的模板不存在" }
            for ((fieldId, value) in values) {
                val field = requireNotNull(fields[fieldId]) { "找不到已填写的字段定义" }
                val error = field.valueError(value, requireValue = true, existing = value)
                require(error == null) { requireNotNull(error) }
            }
        }
    }
}

internal fun FieldDefinition.valueError(value: String, requireValue: Boolean, existing: String?): String? {
    if (value.isBlank()) return if (requireValue) "请填写$name" else null
    val valid = when (type) {
        FieldType.TEXT -> true
        FieldType.LINK -> isWebLink(value)
        FieldType.NUMBER -> value.toBigDecimalOrNull() != null
        FieldType.DATE -> value.toLongOrNull()?.let { it in editableServiceDates } == true
        FieldType.BOOLEAN -> value == "true" || value == "false"
        FieldType.CHOICE -> value in options || value == existing
    }
    return "请检查$name".takeUnless { valid }
}

private fun isWebLink(value: String): Boolean {
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return false
    }
    if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
    return try {
        uri.toURL().host.isNotBlank()
    } catch (_: MalformedURLException) {
        false
    }
}

internal fun LedgerState.templateValueErrors(subscription: Subscription, previous: Subscription?): Map<String, String> {
    val templateId = subscription.templateId ?: return emptyMap()
    val template = availableFieldTemplates()[templateId] ?: return mapOf(templateId to "找不到所选模板，请重新选择")
    val entered = subscription.fieldValues[template.id].orEmpty()
    val old = previous?.fieldValues?.get(template.id).orEmpty()
    return buildMap {
        for (field in template.fields.filterNot(FieldDefinition::retired)) {
            val existing = old[field.id]
            val requireValue = field.required && (previous?.templateId != template.id || existing != null)
            field.valueError(entered[field.id].orEmpty(), requireValue, existing)?.let { put(field.id, it) }
        }
    }
}

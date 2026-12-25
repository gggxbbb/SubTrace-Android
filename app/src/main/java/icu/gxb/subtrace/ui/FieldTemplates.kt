package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.availableFieldTemplates
import icu.gxb.subtrace.domain.containsSuspectedCredential
import icu.gxb.subtrace.domain.saveFieldTemplate
import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.json.Json

@Composable
internal fun FieldTemplateList(state: LedgerState, open: (String) -> Unit) {
    val templates = state.availableFieldTemplates().values.sortedBy(FieldTemplate::name)
    ScrollPage {
        Button(onClick = { open("") }) { Text("新建字段模板") }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            templates.forEachIndexed { index, template ->
                SettingsAction(template.name, index, templates.size, onClick = { open(template.id) })
            }
        }
    }
}

private val fieldDefinitionSaver = Saver<List<FieldDefinition>, String>(save = { fields ->
    Json.encodeToString(fields.map { field ->
        field.copy(name = field.name.takeUnless(::containsSuspectedCredential).orEmpty(),
            options = field.options.map { option -> option.takeUnless(::containsSuspectedCredential).orEmpty() })
    })
}, restore = { Json.decodeFromString(it) })

@Composable
internal fun FieldTemplateForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit) {
    val existing = state.availableFieldTemplates()[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到字段模板")
    val templateId = rememberSaveable(id) { existing?.id ?: newId() }
    var name by rememberLedgerText(id) { existing?.name.orEmpty() }
    var fields by rememberSaveable(id, stateSaver = fieldDefinitionSaver) { mutableStateOf(existing?.fields.orEmpty()) }
    val existingIds = remember(existing) { existing?.fields.orEmpty().mapTo(mutableSetOf(), FieldDefinition::id) }
    GuardFormBack(id, actions.busy, back, name, fields)
    ScrollPage {
        FormGroup { TextField("模板名称", name, { name = it }) }
        fields.forEach { field ->
            key(field.id) {
                FieldDefinitionForm(field, existing = field.id in existingIds,
                    change = { updated -> fields = fields.map { if (it.id == field.id) updated else it } },
                    remove = { fields = fields.filterNot { it.id == field.id } })
            }
        }
        TextButton(onClick = { fields = fields + FieldDefinition(newId(), "", FieldType.TEXT) }) { Text("添加字段") }
        BindFormSave {
            val template = FieldTemplate(templateId, name.trim(), fields.map { field ->
                field.copy(name = field.name.trim(), options = field.options.map(String::trim).filter(String::isNotEmpty))
            })
            actions.update(if (existing == null) "新建字段模板" else "编辑字段模板", done = back) {
                it.saveFieldTemplate(template, existing)
            }
        }
    }
}

@Composable
private fun FieldDefinitionForm(
    field: FieldDefinition,
    existing: Boolean,
    change: (FieldDefinition) -> Unit,
    remove: () -> Unit,
) {
    FormGroup {
        TextField("字段名称", field.name, { change(field.copy(name = it)) }, enabled = !field.retired)
        if (!existing && !field.retired) {
            SelectField("字段类型", field.type, FieldType.entries, ::fieldTypeText) {
                change(field.copy(type = it, options = if (it == FieldType.CHOICE) field.options else emptyList()))
            }
        } else DetailLine("字段类型", fieldTypeText(field.type))
        if (field.type == FieldType.CHOICE && !field.retired) {
            TextField("单选选项（每行一个）", field.options.joinToString("\n"),
                { change(field.copy(options = it.lines())) }, singleLine = false, imeAction = ImeAction.Default)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!field.retired) FilterChip(field.required, onClick = { change(field.copy(required = !field.required)) },
                label = { Text("必填") })
            when {
                !existing -> TextButton(onClick = remove) { Text("移除字段") }
                field.retired -> TextButton(onClick = { change(field.copy(retired = false)) }) { Text("恢复字段") }
                else -> TextButton(onClick = { change(field.copy(retired = true)) }) { Text("停用字段") }
            }
        }
    }
}

@Composable
internal fun rememberSubscriptionFieldValues(
    id: String,
    templates: Map<String, FieldTemplate>,
    subscription: Subscription?,
    draft: EditorDraft = rememberEditorDraft(),
) = rememberSaveable(id, stateSaver = remember(templates, subscription, draft) {
    Saver<Map<String, Map<String, String>>, String>(save = { groups ->
        Json.encodeToString(groups.mapValues { (templateId, values) ->
            val fields = templates[templateId]?.fields.orEmpty().associateBy(FieldDefinition::id)
            values.mapValues { (fieldId, value) ->
                draft.forSavedState(templateId to fieldId, value, fields[fieldId]?.name.orEmpty())
            }
        })
    }, restore = { encoded ->
        Json.decodeFromString<Map<String, Map<String, String?>>>(encoded).mapValues { (templateId, values) ->
            buildMap {
                for ((fieldId, value) in values) {
                    val restored = value ?: draft.privateValue(templateId to fieldId) ?: subscription?.fieldValues?.get(templateId)?.get(fieldId)
                    if (restored != null) put(fieldId, restored)
                }
            }
        }
    })
}) { mutableStateOf(subscription?.fieldValues.orEmpty()) }

@Composable
internal fun SubscriptionTemplateFields(
    templates: Map<String, FieldTemplate>,
    selected: String?,
    values: Map<String, String>,
    errors: Map<String, String>,
    firstErrorModifier: Modifier,
    choose: (String?) -> Unit,
    change: (String, String) -> Unit,
) {
    val template = templates[selected]
    val options = listOf<String?>(null) + templates.values.sortedBy(FieldTemplate::name).map(FieldTemplate::id)
    FormGroup {
        SelectField("字段模板", selected, options, { id -> templates[id]?.name ?: "无" }, choose)
        if (template == null) errors.values.firstOrNull()?.let { message ->
            Text(message, firstErrorModifier, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        template?.fields?.filterNot(FieldDefinition::retired)?.forEach { field ->
            key(template.id, field.id) {
                val value = values[field.id].orEmpty()
                val error = errors[field.id]
                val modifier = if (field.id == errors.keys.firstOrNull()) firstErrorModifier else Modifier
                FieldValueEditor(field, value, error, modifier) { change(field.id, it) }
            }
        }
    }
}

@Composable
private fun FieldValueEditor(field: FieldDefinition, value: String, error: String?, modifier: Modifier, change: (String) -> Unit) {
    val label = field.name
    when (field.type) {
        FieldType.TEXT, FieldType.LINK, FieldType.NUMBER -> {
            val keyboard = when (field.type) {
                FieldType.LINK -> KeyboardType.Uri
                FieldType.NUMBER -> KeyboardType.Decimal
                else -> KeyboardType.Text
            }
            TextField(label, value, change, keyboard, error = error, modifier = modifier, checkCredentials = true)
        }
        FieldType.DATE -> {
            DateField(label, value.toLongOrNull(), error, modifier) { change(it.toString()) }
            if (value.isNotEmpty()) TextButton(onClick = { change("") }) { Text("清除日期") }
        }
        FieldType.BOOLEAN, FieldType.CHOICE -> Column(modifier) {
            val options = if (field.type == FieldType.BOOLEAN) listOf("true", "false") else field.options
            val choices = (listOf("") + options + value).distinct()
            SelectField(label, value, choices, { if (it.isEmpty()) "未填写" else field.format(it) }, change)
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun SubscriptionFieldDetails(state: LedgerState, subscription: Subscription) {
    val templates = state.availableFieldTemplates()
    val active = subscription.templateId
    val filled = subscription.fieldValues.keys.sortedBy { templates.getValue(it).name }
    val groups = listOfNotNull(active) + filled.filter { it != active }
    val uriHandler = LocalUriHandler.current
    for (id in groups) {
        val template = templates.getValue(id)
        val values = subscription.fieldValues[id].orEmpty()
        val shownFields = template.fields.filter { it.id in values }
        val title = if (id == active) template.name else "原字段模板 · ${template.name}"
        FormGroup(title) {
            for (field in shownFields) {
                val value = values.getValue(field.id)
                val label = if (field.retired) "${field.name}（已停用）" else field.name
                if (field.type == FieldType.LINK) {
                    SelectionContainer { DetailLine(label, value) }
                    TextButton(onClick = { uriHandler.openUri(value) }) { Text("打开${field.name}") }
                } else SelectionContainer { DetailLine(label, field.format(value)) }
            }
        }
    }
}

internal fun fieldTypeText(type: FieldType): String = when (type) {
    FieldType.TEXT -> "文本"
    FieldType.LINK -> "链接"
    FieldType.NUMBER -> "数字"
    FieldType.DATE -> "日期"
    FieldType.BOOLEAN -> "是非"
    FieldType.CHOICE -> "单选"
}

private fun FieldDefinition.format(value: String) = when (type) {
    FieldType.DATE -> dateText(value.toLong())
    FieldType.BOOLEAN -> if (value == "true") "是" else "否"
    else -> value
}

package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.changeSubscriptionCategory
import icu.gxb.subtrace.domain.subscriptionCategories

private enum class CategoryEdit(val title: String, val confirmLabel: String) {
    RENAME("重命名分类", "保存"), MERGE("合并分类", "合并"), REMOVE("移除分类", "移除"),
}

@Composable
internal fun SubscriptionCategoriesScreen(state: LedgerState, actions: LedgerActions) {
    val categories = remember(state.subscriptions) { state.subscriptions.values.subscriptionCategories() }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var edit by rememberSaveable { mutableStateOf(CategoryEdit.RENAME) }
    if (categories.isEmpty()) {
        EmptyPage("在订阅表单中填写分类后，即可在这里管理。")
        return
    }
    ScrollPage {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            categories.entries.forEachIndexed { index, (name, members) ->
                SettingsAction(name, index, categories.size, value = "${members.size} 项", enabled = !actions.busy) {
                    selected = name
                    edit = CategoryEdit.RENAME
                }
            }
        }
    }

    val source = selected ?: return
    val members = categories[source] ?: return
    val destinations = categories.keys.filter { it != source }
    CategoryDialog(source, members.size, destinations, edit, actions.busy, onEdit = { edit = it }, dismiss = { selected = null }) { target ->
        val description = when (edit) {
            CategoryEdit.RENAME -> "重命名分类 $source → $target"
            CategoryEdit.MERGE -> "合并分类 $source → $target"
            CategoryEdit.REMOVE -> "移除分类 $source"
        }
        val memberIds = members.mapTo(mutableSetOf(), Subscription::id)
        val merging = edit == CategoryEdit.MERGE
        actions.update(description, done = { selected = null }) { current ->
            current.changeSubscriptionCategory(source, target, memberIds, merging)
        }
    }
}

@Composable
private fun CategoryDialog(
    source: String,
    count: Int,
    destinations: List<String>,
    edit: CategoryEdit,
    busy: Boolean,
    onEdit: (CategoryEdit) -> Unit,
    dismiss: () -> Unit,
    save: (String) -> Unit,
) {
    var name by rememberSaveable(source) { mutableStateOf(source) }
    var mergeTarget by rememberSaveable(source) { mutableStateOf("") }
    val renamed = name.trim()
    val nameTaken = renamed in destinations
    val enabled = when (edit) {
        CategoryEdit.RENAME -> name != source && renamed.isNotEmpty() && renamed != source && !nameTaken
        CategoryEdit.MERGE -> mergeTarget in destinations
        CategoryEdit.REMOVE -> true
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(edit.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (edit) {
                    CategoryEdit.RENAME -> {
                        TextField("分类名称", name, { name = it }, enabled = !busy,
                            error = "已有同名分类，请使用合并".takeIf { nameTaken })
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (destinations.isNotEmpty()) {
                                TextButton(enabled = !busy, onClick = { onEdit(CategoryEdit.MERGE) }) { Text("合并到其他分类") }
                            }
                            TextButton(enabled = !busy, onClick = { onEdit(CategoryEdit.REMOVE) }) {
                                Text("移除分类", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    CategoryEdit.MERGE -> {
                        Text("将「$source」下的 $count 项订阅移到所选分类。")
                        SelectField("目标分类", mergeTarget, destinations, { it.ifEmpty { "请选择分类" } }) { mergeTarget = it }
                    }
                    CategoryEdit.REMOVE -> Text("「$source」下的 $count 项订阅将变为未分类。")
                }
            }
        },
        confirmButton = {
            val colors = if (edit == CategoryEdit.REMOVE) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors()
            TextButton(enabled = enabled && !busy, colors = colors, onClick = {
                save(when (edit) {
                    CategoryEdit.RENAME -> renamed
                    CategoryEdit.MERGE -> mergeTarget
                    CategoryEdit.REMOVE -> ""
                })
            }) { Text(edit.confirmLabel) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { if (edit == CategoryEdit.RENAME) dismiss() else onEdit(CategoryEdit.RENAME) }) {
                Text(if (edit == CategoryEdit.RENAME) "取消" else "返回")
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubscriptionCategoryField(value: String, categories: List<String>, change: (String) -> Unit) {
    if (categories.isEmpty()) {
        TextField("分类", value, change)
        return
    }
    val focus = LocalFocusManager.current
    var expanded by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(true) }
    val choices = if (showAll) categories else categories.filter { it != value && it.contains(value.trim(), ignoreCase = true) }
    val menuVisible = expanded && choices.isNotEmpty()
    ExposedDropdownMenuBox(expanded = menuVisible, onExpandedChange = { expanded = it; showAll = true }) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                change(it)
                showAll = false
                expanded = true
            },
            label = { Text("分类") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = {
                expanded = false
                focus.moveFocus(FocusDirection.Next)
            }),
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable).fillMaxWidth(),
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(menuVisible,
                    Modifier.menuAnchor(ExposedDropdownMenuAnchorType.SecondaryEditable))
            },
        )
        ExposedDropdownMenu(expanded = menuVisible, onDismissRequest = { expanded = false }) {
            choices.forEachIndexed { index, category ->
                SelectableDropdownMenuItem(selected = category == value, text = { Text(category) },
                    shapes = MenuDefaults.itemShape(index, choices.size),
                    selectedLeadingIcon = { Icon(Icons.Rounded.Check, null) }, onClick = {
                    change(category)
                    expanded = false
                })
            }
        }
    }
}

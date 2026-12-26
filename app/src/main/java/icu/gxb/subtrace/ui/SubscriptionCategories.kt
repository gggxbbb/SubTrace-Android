package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.createCategory
import icu.gxb.subtrace.domain.removeCategory
import icu.gxb.subtrace.domain.renameCategory
import icu.gxb.subtrace.domain.moveCategoryMembers
import icu.gxb.subtrace.platform.newId

private enum class CategoryEdit(val title: String, val confirmLabel: String) {
    CREATE("新建分类", "创建"), MOVE("移动订阅", "移动"),
    RENAME("重命名分类", "保存"), MERGE("合并分类", "合并"), REMOVE("移除分类", "移除"),
}

internal const val UNCATEGORIZED = "@uncategorized"
private const val NEW_CATEGORY = "@new"

@Composable
internal fun SubscriptionCategoriesScreen(
    state: LedgerState, actions: LedgerActions, id: String?, open: (String) -> Unit, back: () -> Unit,
) {
    val categories = remember(state.categories) { state.categories.values.sortedBy(SubscriptionCategory::name) }
    val groups = remember(state.subscriptions) { state.subscriptions.values.groupBy(Subscription::categoryId) }
    val listing = id.isNullOrEmpty()
    val source = state.categories[id]
    if (!listing && id != UNCATEGORIZED && source == null) {
        EmptyPage("此分类已移除", actionLabel = "返回分类列表", onAction = back)
        return
    }
    val members = remember(groups, source?.id) { groups[source?.id].orEmpty().sortedBy(Subscription::name) }
    var selected by rememberSaveable(id) { mutableStateOf(emptyList<String>()) }
    var edit by rememberSaveable(id) { mutableStateOf<CategoryEdit?>(null) }
    var menu by remember { mutableStateOf(false) }
    val memberIds = remember(members) { members.mapTo(mutableSetOf(), Subscription::id) }
    val selection = selected.filterTo(mutableSetOf()) { it in memberIds }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                if (listing) {
                    FilledTonalButton(onClick = { edit = CategoryEdit.CREATE }, enabled = !actions.busy) { Text("新建分类") }
                } else {
                    FilledTonalButton(onClick = { edit = CategoryEdit.MOVE }, enabled = selection.isNotEmpty() && !actions.busy) {
                        Text(if (selection.isEmpty()) "移动订阅" else "移动订阅（${selection.size}）")
                    }
                    if (source != null) Box {
                        IconButton(onClick = { menu = true }, enabled = !actions.busy) { Icon(Icons.Rounded.MoreVert, "分类菜单") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            listOf(CategoryEdit.RENAME, CategoryEdit.MERGE, CategoryEdit.REMOVE).forEach { operation ->
                                DropdownMenuItem(text = { Text(operation.title) }, enabled = operation != CategoryEdit.MERGE || categories.size > 1,
                                    onClick = { menu = false; edit = operation })
                            }
                        }
                    }
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (listing) {
                    item(key = UNCATEGORIZED) {
                        SettingsAction("未分类", 0, categories.size + 1, value = "${groups[null].orEmpty().size} 项") { open(UNCATEGORIZED) }
                    }
                    itemsIndexed(categories, key = { _, category -> category.id }) { index, category ->
                        SettingsAction(category.displayName, index + 1, categories.size + 1, value = "${groups[category.id].orEmpty().size} 项") {
                            open(category.id)
                        }
                    }
                } else if (members.isEmpty()) {
                    item { Text("暂无订阅", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    itemsIndexed(members, key = { _, sub -> sub.id }) { _, sub ->
                        val checked = sub.id in selection
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, enabled = !actions.busy, role = Role.Checkbox) {
                            selected = if (it) selected + sub.id else selected - sub.id
                        }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Checkbox(checked = checked, onCheckedChange = null, enabled = !actions.busy)
                            Text(sub.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
    val operation = edit ?: return
    val confirmedMembers = rememberSaveable(operation) {
        ArrayList(if (operation == CategoryEdit.MOVE) selection else memberIds)
    }.toSet()
    val attachedBudgets = state.budgets.filterValues { source != null && it.category?.id == source.id }
    CategoryDialog(operation, source, categories, confirmedMembers.size, attachedBudgets.size,
        actions.busy, dismiss = { edit = null }) { name, destinationId ->
        val creating = operation == CategoryEdit.CREATE || destinationId == NEW_CATEGORY
        val destination = if (creating) SubscriptionCategory(newId(), name) else state.categories[destinationId]
        val description = when (operation) {
            CategoryEdit.CREATE -> "新建分类 $name"
            CategoryEdit.RENAME -> "重命名分类 ${source!!.name} → $name"
            CategoryEdit.MERGE -> "合并分类 ${source!!.name} → ${destination!!.name}"
            CategoryEdit.REMOVE -> "移除分类 ${source!!.name}"
            CategoryEdit.MOVE -> "移动 ${confirmedMembers.size} 项订阅：${source?.name ?: "未分类"} → ${destination?.name ?: "未分类"}"
        }
        actions.update(description, done = {
            edit = null
            selected = emptyList()
            if (operation == CategoryEdit.MERGE || operation == CategoryEdit.REMOVE) back()
        }) { current ->
            val next = if (creating) current.createCategory(checkNotNull(destination)) else current
            when (operation) {
                CategoryEdit.CREATE -> next
                CategoryEdit.RENAME -> next.renameCategory(checkNotNull(source), name)
                CategoryEdit.MERGE, CategoryEdit.REMOVE -> {
                    val removed = checkNotNull(source)
                    require(next.budgets.filterValues { it.category?.id == removed.id } == attachedBudgets) { "分类预算已变化，请重新确认" }
                    next.removeCategory(removed, destination, confirmedMembers)
                }
                CategoryEdit.MOVE -> next.moveCategoryMembers(source, destination, confirmedMembers)
            }
        }
    }
}

@Composable
private fun CategoryDialog(
    edit: CategoryEdit,
    source: SubscriptionCategory?,
    categories: List<SubscriptionCategory>,
    count: Int,
    budgetCount: Int,
    busy: Boolean,
    dismiss: () -> Unit,
    save: (String, String?) -> Unit,
) {
    var name by rememberLedgerText(edit) { if (edit == CategoryEdit.RENAME) source!!.name else "" }
    var target by rememberSaveable(edit) { mutableStateOf("") }
    val destinations = buildList {
        categories.filter { it.id != source?.id }.forEach { add(it.id) }
        if (edit == CategoryEdit.MOVE) {
            if (source != null) add(UNCATEGORIZED)
            add(NEW_CATEGORY)
        }
    }
    val renamed = name.trim()
    val needsName = edit == CategoryEdit.RENAME || edit == CategoryEdit.CREATE || target == NEW_CATEGORY
    val nameTaken = categories.any { it.name == renamed && (edit != CategoryEdit.RENAME || it.id != source?.id) }
    val enabled = when {
        needsName -> renamed.isNotEmpty() && !nameTaken && (edit != CategoryEdit.RENAME || renamed != source?.name)
        edit == CategoryEdit.REMOVE -> true
        else -> target in destinations && (edit != CategoryEdit.MOVE || count > 0)
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(edit.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (edit == CategoryEdit.REMOVE) Text("「${source!!.name}」下的 $count 项订阅将变为未分类。")
                if (budgetCount > 0 && (edit == CategoryEdit.REMOVE || edit == CategoryEdit.MERGE)) {
                    Text("「${source!!.name}」的 $budgetCount 项预算将一并移除。", color = MaterialTheme.colorScheme.error)
                }
                if (edit == CategoryEdit.MERGE || edit == CategoryEdit.MOVE) {
                    if (edit == CategoryEdit.MERGE) Text("将「${source!!.name}」下的 $count 项订阅移到所选分类。")
                    SelectField("目标分类", target.takeIf { it in destinations }.orEmpty(), destinations, { id -> when (id) {
                        "" -> "请选择分类"
                        UNCATEGORIZED -> "未分类"
                        NEW_CATEGORY -> "新建分类"
                        else -> categories.first { it.id == id }.displayName
                    } }) { target = it }
                }
                if (needsName) {
                    TextField("分类名称", name, { name = it }, enabled = !busy,
                        error = if (nameTaken && edit == CategoryEdit.RENAME) "已有同名分类，请使用合并" else "已有同名分类".takeIf { nameTaken })
                }
            }
        },
        confirmButton = {
            val colors = if (edit == CategoryEdit.REMOVE) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors()
            TextButton(enabled = enabled && !busy, colors = colors, onClick = {
                save(renamed, target.takeIf(String::isNotEmpty))
            }) { Text(edit.confirmLabel) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = dismiss) { Text("取消") }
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
    val credentialNotice = LocalCredentialNotice.current
    val credentialWarning = credentialFieldWarning(value, "分类")
    var expanded by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(true) }
    val choices = if (showAll) categories else categories.filter { it != value && it.contains(value.trim(), ignoreCase = true) }
    val menuVisible = expanded && choices.isNotEmpty()
    ExposedDropdownMenuBox(expanded = menuVisible, onExpandedChange = { expanded = it; showAll = true }) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                credentialNotice()
                change(it)
                showAll = false
                expanded = true
            },
            label = { Text("分类") },
            isError = credentialWarning != null,
            supportingText = credentialWarning?.let { warning -> { Text(warning) } },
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

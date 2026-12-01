package icu.gxb.subtrace.platform

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import icu.gxb.subtrace.domain.IconBrand
import icu.gxb.subtrace.domain.IconSymbol
import icu.gxb.subtrace.domain.IconTone
import icu.gxb.subtrace.domain.SubscriptionIcon
import kotlinx.serialization.json.Json
import java.io.IOException

private val iconSaver = Saver<SubscriptionIcon?, String>(
    save = { Json.encodeToString(it) }, restore = { Json.decodeFromString<SubscriptionIcon?>(it) },
)

@Composable
internal fun rememberIconDraft(key: String, initial: SubscriptionIcon?): MutableState<SubscriptionIcon?> =
    rememberSaveable(key, stateSaver = iconSaver) { mutableStateOf(initial) }

@Composable
internal fun SubscriptionIconField(name: String, packageName: String?, value: SubscriptionIcon?, change: (SubscriptionIcon?) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { editing = true },
        leadingContent = { SubscriptionAvatar(value, name, packageName) },
        headlineContent = { Text("订阅图标") }, supportingContent = { Text(iconTitle(value)) },
        trailingContent = { Icon(Icons.Rounded.Edit, null) },
    )
    if (editing) IconPicker(name, packageName, value, dismiss = { editing = false }, apply = {
        change(it)
        editing = false
    })
}

private enum class IconPage(val title: String) { AUTO("自动"), SYMBOL("图形"), BRAND("品牌"), PHOTO("图片") }

@Composable
private fun IconSourceSelector(page: IconPage, enabled: Boolean, select: (IconPage) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        if (maxWidth < 68.dp * fontScale.coerceAtLeast(1f) * IconPage.entries.size) {
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconPage.entries.forEach { item ->
                    FilterChip(selected = page == item, enabled = enabled, onClick = { select(item) },
                        label = { Text(item.title) }, leadingIcon = if (page == item) {
                            { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }
                        } else null)
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                IconPage.entries.forEachIndexed { index, item ->
                    SegmentedButton(selected = page == item, enabled = enabled,
                        shape = SegmentedButtonDefaults.itemShape(index, IconPage.entries.size),
                        onClick = { select(item) }) { Text(item.title) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IconPicker(name: String, packageName: String?, current: SubscriptionIcon?, dismiss: () -> Unit, apply: (SubscriptionIcon?) -> Unit) {
    var draft by rememberIconDraft("picker", current)
    var page by rememberSaveable {
        mutableStateOf(when (current) {
            is SubscriptionIcon.Symbol -> IconPage.SYMBOL
            is SubscriptionIcon.Brand -> IconPage.BRAND
            is SubscriptionIcon.Photo -> IconPage.PHOTO
            null -> IconPage.AUTO
        })
    }
    var query by rememberSaveable { mutableStateOf("") }
    var pendingImage by rememberSaveable { mutableStateOf<String?>(null) }
    val reading = pendingImage != null
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            error = null
            pendingImage = uri.toString()
        }
    }
    LaunchedEffect(pendingImage) {
        val uri = pendingImage ?: return@LaunchedEffect
        try {
            draft = readIconPhoto(context, uri.toUri())
        } catch (e: IOException) {
            error = "无法读取图片，请选择其他图片"
        } catch (e: IllegalArgumentException) {
            error = e.message ?: "请选择有效的图片"
        } catch (e: SecurityException) {
            error = "请重新选择图片以授予读取权限"
        }
        pendingImage = null
    }
    val preview = when (page) {
        IconPage.AUTO -> null
        IconPage.SYMBOL -> draft as? SubscriptionIcon.Symbol
        IconPage.BRAND -> draft as? SubscriptionIcon.Brand
        IconPage.PHOTO -> draft as? SubscriptionIcon.Photo
    }
    val tone = when (preview) {
        is SubscriptionIcon.Symbol -> preview.tone
        is SubscriptionIcon.Brand -> preview.tone
        else -> null
    }
    val brands = remember(query) {
        val text = query.trim()
        IconBrand.entries.filter { brand ->
            brand.title.contains(text, true) || brand.asset.contains(text, true) || brand.aliases.any { it.contains(text, true) }
        }.sortedBy { it.title.lowercase() }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(76.dp),
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val label = if (page != IconPage.AUTO && preview == null) "尚未选择" else iconTitle(preview)
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                        heading()
                        stateDescription = label
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        SubscriptionAvatar(preview, name, packageName, size = 56.dp)
                        Text("选择订阅图标", style = MaterialTheme.typography.headlineSmall)
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    IconSourceSelector(page, !reading) { page = it; error = null; focusManager.clearFocus() }
                }
                if (page == IconPage.AUTO) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("依次使用关联应用图标、匹配的品牌图标或名称首字。", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                }
                if (tone != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconTone.entries.forEach { color ->
                            val (background, foreground) = color.colors()
                            Box(Modifier.size(48.dp).clip(CircleShape).selectable(tone == color, role = Role.RadioButton) {
                                draft = when (val active = preview) {
                                    is SubscriptionIcon.Symbol -> active.copy(tone = color)
                                    is SubscriptionIcon.Brand -> active.copy(tone = color)
                                    else -> active
                                }
                            }.semantics { contentDescription = color.title }, contentAlignment = Alignment.Center) {
                                Surface(modifier = Modifier.size(32.dp), shape = CircleShape, color = background, contentColor = foreground) {
                                    if (tone == color) Icon(Icons.Rounded.Check, null, Modifier.padding(6.dp))
                                }
                            }
                        }
                    }
                }
                if (page == IconPage.SYMBOL) items(IconSymbol.entries, key = { it.name }) { symbol ->
                    val candidate = SubscriptionIcon.Symbol(symbol, tone ?: IconTone.PRIMARY)
                    IconTile(candidate, preview == candidate) { draft = candidate }
                }
                if (page == IconPage.BRAND) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("搜索品牌") },
                            leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true)
                    }
                    if (brands.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("没有匹配的品牌", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(brands, key = { it.name }) { brand ->
                        val candidate = SubscriptionIcon.Brand(brand, tone ?: IconTone.SECONDARY)
                        IconTile(candidate, preview == candidate) {
                            draft = candidate
                            focusManager.clearFocus()
                        }
                    }
                }
                if (page == IconPage.PHOTO) item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, enabled = !reading) {
                            if (reading) CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "正在读取图片" }, strokeWidth = 2.dp)
                            else Text(if (preview == null) "选择本机图片" else "更换图片")
                        }
                        error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = dismiss) { Text("取消") }
                Button(onClick = { apply(preview) }, enabled = !reading && (page == IconPage.AUTO || preview != null)) { Text("使用图标") }
            }
        }
    }
}

@Composable
private fun IconTile(candidate: SubscriptionIcon, selected: Boolean, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        border = if (selected) BorderStroke(2.dp, colors.primary) else null) {
        Column(Modifier.fillMaxWidth().heightIn(min = 78.dp).selectable(selected, role = Role.RadioButton, onClick = select)
            .padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            SubscriptionAvatar(candidate, "", null, size = 38.dp)
            Text(iconTitle(candidate), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

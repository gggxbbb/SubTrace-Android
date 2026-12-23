package icu.gxb.subtrace.platform

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.icu.text.BreakIterator
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import icu.gxb.subtrace.R
import icu.gxb.subtrace.ui.LedgerSearchField
import icu.gxb.subtrace.ui.LedgerSheet
import java.io.File
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LinkedApp(
    val packageName: String,
    val label: String,
    val icon: Bitmap?,
    val launcher: ComponentName?,
)

private val LocalPackageVersions = staticCompositionLocalOf<StateFlow<Map<String, Long>>> {
    MutableStateFlow(emptyMap())
}

@Composable
internal fun ObserveInstalledApps(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val versions = remember(context) { MutableStateFlow(emptyMap<String, Long>()) }
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val changed = intent.data?.schemeSpecificPart ?: return
                val before = versions.value
                versions.value = before + (changed to (before.getOrDefault(changed, 0L) + 1L))
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
    CompositionLocalProvider(LocalPackageVersions provides versions, content = content)
}

internal class LinkedAppDirectory(context: Context) {
    private val context = context.applicationContext
    private val packageManager = this.context.packageManager
    private val cache = this.context.getSharedPreferences("linked_app_labels", Context.MODE_PRIVATE)
    private val iconDirectory = File(this.context.filesDir, "linked_app_icons")

    suspend fun available(): List<LinkedApp> = withContext(Dispatchers.IO) {
        val collator = Collator.getInstance(Locale.getDefault())
        launcherActivities()
            .asSequence()
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map(::toLinkedApp)
            .sortedWith { first, second ->
                collator.compare(first.label, second.label).takeIf { it != 0 }
                    ?: first.packageName.compareTo(second.packageName)
            }
            .toList()
    }

    suspend fun info(packageName: String): LinkedApp = withContext(Dispatchers.IO) {
        val installed = launcherActivities(packageName).firstOrNull()?.let(::toLinkedApp)
        if (installed != null) {
            remember(installed)
            installed
        } else {
            cached(packageName)
        }
    }

    fun cached(packageName: String): LinkedApp = synchronized(cacheLock) {
        val iconFile = iconFile(packageName)
        LinkedApp(
            packageName = packageName,
            label = cache.getString(packageName, null) ?: packageName,
            icon = if (iconFile.baseFile.isFile) iconFile.openRead().use(BitmapFactory::decodeStream) else null,
            launcher = null,
        )
    }

    suspend fun remember(app: LinkedApp) = withContext(Dispatchers.IO) {
        val icon = app.icon ?: return@withContext
        synchronized(cacheLock) {
            val iconFile = iconFile(app.packageName)
            val stream = iconFile.startWrite()
            try {
                check(icon.compress(Bitmap.CompressFormat.PNG, 100, stream))
                iconFile.finishWrite(stream)
            } catch (error: Exception) {
                iconFile.failWrite(stream)
                throw error
            }
            cache.edit().putString(app.packageName, app.label).apply()
        }
    }

    fun launch(from: Context, launcher: ComponentName): Boolean {
        val intent = Intent.makeMainActivity(launcher).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            from.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun launcherActivities(packageName: String? = null): List<ResolveInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        return if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            packageManager.queryIntentActivities(intent, 0)
        }
    }

    private fun toLinkedApp(activity: ResolveInfo): LinkedApp {
        val packageName = activity.activityInfo.packageName
        val app = activity.activityInfo.applicationInfo
        return LinkedApp(
            packageName = packageName,
            label = app.loadLabel(packageManager).toString().ifBlank { packageName },
            icon = app.loadIcon(packageManager).toBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888),
            launcher = ComponentName(packageName, activity.activityInfo.name),
        )
    }

    private fun iconFile(packageName: String) = AtomicFile(File(iconDirectory, "${Uri.encode(packageName)}.png"))

    private companion object {
        const val ICON_SIZE = 96
        val cacheLock = Any()
    }
}

@Composable
fun LinkedAppAvatar(
    packageName: String?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    fallbackText: String? = null,
    size: Dp = 40.dp,
) {
    val app = linkedAppInfo(rememberAppDirectory(), packageName)
    val brand = remember(fallbackText) { fallbackText?.let(BrandIcons::match) }
    if (app?.icon == null && brand != null) {
        val context = LocalContext.current
        val image = remember(brand, context) { BrandIcons.image(context, brand).asImageBitmap() }
        Surface(modifier.size(size), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
            Image(image, contentDescription, Modifier.padding(size * 0.2f),
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onSecondaryContainer))
        }
    } else {
        AppAvatar(app?.icon, contentDescription, fallbackText ?: app?.label, modifier, size)
    }
}

@Composable
fun LinkedAppField(
    packageName: String?,
    onPackageChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
    showOpenButton: Boolean = false,
    onLabelSelected: (String) -> Unit = {},
    initiallyChoosing: Boolean = false,
) {
    val directory = rememberAppDirectory()
    val app = linkedAppInfo(directory, packageName)
    var choosing by rememberSaveable { mutableStateOf(initiallyChoosing) }
    var savingSelection by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(modifier) {
        ListItem(
            headlineContent = { Text(stringResource(if (packageName == null) R.string.linked_app_title else R.string.linked_app_change)) },
            supportingContent = {
                Text(
                    when {
                        packageName == null -> stringResource(R.string.linked_app_empty)
                        app == null -> packageName
                        app.launcher == null -> stringResource(R.string.linked_app_unavailable, app.label)
                        else -> app.label
                    },
                )
            },
            leadingContent = { AppAvatar(app?.icon, null, app?.label) },
            trailingContent = if (packageName == null) null else {
                { TextButton(onClick = { onPackageChange(null) }) { Text(stringResource(R.string.linked_app_remove)) } }
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { choosing = true },
        )
        if (showOpenButton) LinkedAppLaunchButton(directory, app?.launcher, Modifier.align(Alignment.End))
    }

    if (choosing) {
        LinkedAppPicker(
            directory = directory,
            onDismiss = { if (!savingSelection) choosing = false },
            onSelect = { selected ->
                if (!savingSelection) {
                    savingSelection = true
                    scope.launch {
                        try {
                            directory.remember(selected)
                            onPackageChange(selected.packageName)
                            onLabelSelected(selected.label)
                            choosing = false
                        } finally {
                            savingSelection = false
                        }
                    }
                }
            },
        )
    }
}

@Composable
fun LinkedAppOpenButton(packageName: String?, modifier: Modifier = Modifier) {
    if (packageName == null) return
    val directory = rememberAppDirectory()
    val app = linkedAppInfo(directory, packageName)
    LinkedAppLaunchButton(directory, app?.launcher, modifier)
}

@Composable
private fun LinkedAppLaunchButton(directory: LinkedAppDirectory, launcher: ComponentName?, modifier: Modifier) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    if (launcher != null) {
        FilledTonalButton(onClick = { failed = !directory.launch(context, launcher) }, modifier = modifier,
            shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.linked_app_open))
        }
    }
    if (failed) {
        AlertDialog(
            onDismissRequest = { failed = false },
            title = { Text(stringResource(R.string.linked_app_open_failed)) },
            confirmButton = {
                TextButton(onClick = { failed = false }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LinkedAppPicker(
    directory: LinkedAppDirectory,
    onDismiss: () -> Unit,
    onSelect: (LinkedApp) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val versions = LocalPackageVersions.current
    val apps by produceState<List<LinkedApp>?>(null, directory, lifecycle, versions) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            versions.collectLatest { value = directory.available() }
        }
    }
    val visible = remember(apps, query) {
        val search = query.trim()
        apps?.filter { it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true) }
    }

    LedgerSheet(onDismiss) { close ->
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.linked_app_choose), style = MaterialTheme.typography.headlineSmallEmphasized)
            LedgerSearchField(query, { query = it }, stringResource(R.string.linked_app_search), Modifier.fillMaxWidth())
            when {
                visible == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
                visible.isEmpty() -> Text(stringResource(R.string.linked_app_no_results),
                    modifier = Modifier.padding(vertical = 16.dp))
                else -> LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(visible, key = { it.packageName }) { app ->
                        ListItem(
                            headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(app.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { AppAvatar(app.icon, null, app.label) },
                            modifier = Modifier.clickable(role = Role.Button) { close { onSelect(app) } },
                        )
                    }
                }
            }
            FilledTonalButton(onClick = { close(onDismiss) }, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.align(Alignment.End)) { Text(stringResource(android.R.string.cancel)) }
        }
    }
}

@Composable
private fun AppAvatar(
    bitmap: Bitmap?,
    contentDescription: String?,
    fallbackText: String?,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    if (bitmap != null) {
        val image = remember(bitmap) { bitmap.asImageBitmap() }
        Image(image, contentDescription, modifier.size(size))
    } else {
        val letter = remember(fallbackText) {
            val text = fallbackText.orEmpty().trimStart()
            if (text.isEmpty()) "" else {
                val iterator = BreakIterator.getCharacterInstance().apply { setText(text) }
                text.substring(0, iterator.next()).uppercase(Locale.getDefault())
            }
        }
        Surface(modifier.size(size).clearAndSetSemantics {
            if (contentDescription != null) this.contentDescription = contentDescription
        }, shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
            Box(contentAlignment = Alignment.Center) {
                if (letter.isEmpty()) Icon(Icons.Rounded.Star, null, Modifier.size(size * 0.55f))
                else Text(letter, style = MaterialTheme.typography.titleMedium,
                    fontSize = (size.value * 0.45f).sp, lineHeight = (size.value * 0.52f).sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun rememberAppDirectory(): LinkedAppDirectory {
    val context = LocalContext.current.applicationContext
    return remember(context) { LinkedAppDirectory(context) }
}

@Composable
private fun linkedAppInfo(directory: LinkedAppDirectory, packageName: String?): LinkedApp? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val versions = LocalPackageVersions.current
    val linked by produceState<LinkedApp?>(null, packageName, directory, lifecycle, versions) {
        value = null
        if (packageName != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                versions.map { it[packageName] }.distinctUntilChanged().collectLatest {
                    value = directory.info(packageName)
                }
            }
        }
    }
    return linked?.takeIf { it.packageName == packageName }
}

package com.gggxbbb.subtrace.platform

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.gggxbbb.subtrace.R
import java.io.File
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LinkedApp(
    val packageName: String,
    val label: String,
    val icon: Bitmap?,
    val launcher: ComponentName?,
)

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
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    fallbackText: String? = null,
) {
    val app = linkedAppInfo(rememberAppDirectory(), packageName)
    AppAvatar(app?.icon, contentDescription, fallbackText ?: app?.label, modifier)
}

@Composable
fun LinkedAppField(
    packageName: String?,
    onPackageChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
    showOpenButton: Boolean = false,
    onLabelSelected: (String) -> Unit = {},
) {
    val directory = rememberAppDirectory()
    val app = linkedAppInfo(directory, packageName)
    var choosing by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(modifier) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.linked_app_title)) },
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
            modifier = Modifier.clickable(role = Role.Button) { choosing = true },
        )
        if (showOpenButton) LinkedAppLaunchButton(directory, app?.launcher, Modifier.align(Alignment.End))
    }

    if (choosing) {
        LinkedAppPicker(
            directory = directory,
            currentPackage = packageName,
            onDismiss = { choosing = false },
            onSelect = { selected ->
                choosing = false
                if (selected == null) {
                    onPackageChange(null)
                } else {
                    scope.launch {
                        directory.remember(selected)
                        onPackageChange(selected.packageName)
                        onLabelSelected(selected.label)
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
        TextButton(onClick = { failed = !directory.launch(context, launcher) }, modifier = modifier) {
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

@Composable
private fun LinkedAppPicker(
    directory: LinkedAppDirectory,
    currentPackage: String?,
    onDismiss: () -> Unit,
    onSelect: (LinkedApp?) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val apps by produceState<List<LinkedApp>?>(null, directory, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = directory.available()
            awaitCancellation()
        }
    }
    val visible = remember(apps, query) {
        val search = query.trim()
        apps?.filter { it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.linked_app_choose)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.linked_app_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    visible == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    visible.isEmpty() -> Text(
                        stringResource(R.string.linked_app_no_results),
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(visible, key = { it.packageName }) { app ->
                            ListItem(
                                headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    Text(app.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                leadingContent = { AppAvatar(app.icon, null, app.label) },
                                modifier = Modifier.clickable(role = Role.Button) { onSelect(app) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        dismissButton = if (currentPackage != null) {
            { TextButton(onClick = { onSelect(null) }) { Text(stringResource(R.string.linked_app_remove)) } }
        } else {
            null
        },
    )
}

@Composable
private fun AppAvatar(
    bitmap: Bitmap?,
    contentDescription: String?,
    fallbackText: String?,
    modifier: Modifier = Modifier,
) {
    if (bitmap != null) {
        val image = remember(bitmap) { bitmap.asImageBitmap() }
        Image(image, contentDescription, modifier.size(40.dp).clip(CircleShape))
    } else {
        Surface(modifier.size(40.dp), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
            Box(contentAlignment = Alignment.Center) {
                Text(fallbackText.orEmpty().trimStart().take(1).uppercase(), style = MaterialTheme.typography.titleMedium)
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
    val linked by produceState<LinkedApp?>(null, packageName, directory, lifecycle) {
        value = null
        if (packageName != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                value = directory.info(packageName)
                awaitCancellation()
            }
        }
    }
    return linked?.takeIf { it.packageName == packageName }
}

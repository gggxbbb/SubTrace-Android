package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.R

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WelcomeScreen(create: () -> Unit, chooseApp: () -> Unit, restore: () -> Unit) {
    BoxWithConstraints {
        val short = maxHeight < 320.dp
        val compact = maxHeight < 440.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        WelcomeActions(short, compact, create, chooseApp, restore)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WelcomeActions(short: Boolean, compact: Boolean, create: () -> Unit, chooseApp: () -> Unit, restore: () -> Unit) {
    ScrollPage {
        Column(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = 440.dp).fillMaxWidth()
                .padding(vertical = if (compact) 0.dp else 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp),
        ) {
            if (!short) {
                Surface(shape = MaterialShapes.SoftBurst.toShape(), color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                    Box(Modifier.size(if (compact) 56.dp else 80.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_subtrace), null, Modifier.size(if (compact) 32.dp else 44.dp))
                    }
                }
                Text("开始记录你的订阅", Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
                if (!compact) {
                    Text("记录实付金额、服务期限和到期提醒。", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Spacer(Modifier.size(8.dp))
                }
            }
            Button(onClick = create, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "新建订阅" },
                shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("添加第一项订阅")
            }
            FilledTonalButton(onClick = chooseApp, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                Icon(painterResource(R.drawable.ic_grid_view), null)
                Spacer(Modifier.width(8.dp))
                Text("从已安装应用中选择")
            }
            OutlinedButton(onClick = restore, modifier = Modifier.fillMaxWidth()) {
                Icon(painterResource(R.drawable.ic_file_upload), null)
                Spacer(Modifier.width(8.dp))
                Text("从备份恢复")
            }
        }
    }
}

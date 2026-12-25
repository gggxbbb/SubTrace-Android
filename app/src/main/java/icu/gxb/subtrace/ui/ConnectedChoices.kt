package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> ConnectedChoices(choices: List<T>, selectedChoice: T, label: (T) -> String,
    enabled: Boolean = true, minChoiceWidth: Dp = 96.dp, onSelect: (T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale
        val rowWidth = minOf(maxWidth, 560.dp)
        if (rowWidth < minChoiceWidth * choices.size * scale) {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                choices.forEachIndexed { index, choice ->
                    val checked = choice == selectedChoice
                    SegmentedListItem(selected = checked, enabled = enabled, onClick = { if (!checked) onSelect(choice) },
                        modifier = Modifier.semantics { role = Role.RadioButton },
                        shapes = ListItemDefaults.segmentedShapes(index, choices.size),
                        leadingContent = { RadioButton(checked, onClick = null) }) { Text(label(choice)) }
                }
            }
        } else Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            val padding = if (rowWidth < 96.dp * choices.size * scale) PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                else ToggleButtonDefaults.contentPaddingFor(ToggleButtonDefaults.MinHeight)
            choices.forEachIndexed { index, choice ->
                val checked = selectedChoice == choice
                ToggleButton(checked = checked, enabled = enabled, onCheckedChange = { if (it) onSelect(choice) },
                    contentPadding = padding,
                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton; selected = checked },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }) { Text(label(choice)) }
            }
        }
    }
}

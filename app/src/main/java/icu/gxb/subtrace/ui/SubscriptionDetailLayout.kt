package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.domain.Subscription

internal data class SubscriptionCoveragePresentation(
    val plan: String?,
    val status: String,
    val headline: String,
    val dates: String?,
    val currentPeriod: SubscriptionPeriodPresentation?,
)

internal data class SubscriptionPeriodPresentation(
    val dates: String,
    val dateProgress: Float,
)

private enum class DetailTab(val label: String) {
    OVERVIEW("概况"),
    RECORDS("记录"),
    PROFILE("资料"),
}

@Composable
internal fun SubscriptionDetailLayout(
    subscription: Subscription,
    coverage: SubscriptionCoveragePresentation,
    closeDetail: (() -> Unit)?,
    actions: @Composable ColumnScope.() -> Unit,
    overview: @Composable ColumnScope.() -> Unit,
    records: @Composable ColumnScope.() -> Unit,
    profile: @Composable ColumnScope.() -> Unit,
) = key(subscription.id) {
    var tab by rememberSaveable(subscription.id) { mutableStateOf(DetailTab.OVERVIEW) }
    val sectionState = rememberSaveableStateHolder()
    ScrollPage {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SubscriptionAvatar(subscription, size = 56.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(subscription.name, style = MaterialTheme.typography.headlineSmall)
                coverage.plan?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (closeDetail != null) CloseDetailButton(closeDetail)
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (coverage.headline != coverage.status) {
                    Text(coverage.status, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge)
                }
                Text(coverage.headline, style = MaterialTheme.typography.headlineMediumEmphasized.tabularNumbers())
                coverage.dates?.let { Text(it, style = MaterialTheme.typography.bodyLarge.tabularNumbers()) }
                coverage.currentPeriod?.let { period ->
                    Text("本期服务 · ${period.dates}", style = MaterialTheme.typography.bodySmall.tabularNumbers())
                    LinearProgressIndicator(
                        progress = { period.dateProgress },
                        modifier = Modifier.fillMaxWidth().testTag("subscription-date-progress").semantics {
                            contentDescription = "本期服务日期进度"
                        },
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f),
                    )
                }
            }
        }
        actions()
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            DetailTab.entries.forEach { item ->
                Tab(selected = tab == item, onClick = { tab = item }, text = { Text(item.label) })
            }
        }
        sectionState.SaveableStateProvider(tab.name) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (tab) {
                    DetailTab.OVERVIEW -> overview()
                    DetailTab.RECORDS -> records()
                    DetailTab.PROFILE -> profile()
                }
            }
        }
    }
}

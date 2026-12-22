package icu.gxb.subtrace.data

import icu.gxb.subtrace.data.eventlog.LedgerPreview
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.UpgradeSource

internal sealed interface UpgradeRevertChoice {
    data object KeepPayment : UpgradeRevertChoice
    data class UseSource(val paymentId: String?) : UpgradeRevertChoice
    data object RemovePayment : UpgradeRevertChoice
}

internal data class RevertUpgradeDependency(val payment: Payment, val sources: List<UpgradeSource>)

internal class RevertPreview(
    val revisionId: String,
    val description: String,
    val expectedHead: String?,
    internal val expectedDataset: String?,
    val changes: List<RecordDiff>,
    val preserved: List<String>,
    val dependencies: List<RevertUpgradeDependency>,
    val planEffects: List<PlanCostChange>,
    val blockedReason: String?,
    val categorySummary: String? = null,
    val credentialLocations: Set<String> = emptySet(),
    internal val journalPreview: LedgerPreview? = null,
) {
    val canApply: Boolean get() = blockedReason == null && changes.isNotEmpty()
}

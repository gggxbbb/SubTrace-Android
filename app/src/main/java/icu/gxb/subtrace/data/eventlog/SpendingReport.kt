package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.BudgetBasis
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.Report
import icu.gxb.subtrace.domain.Reports
import java.math.BigDecimal

internal data class SpendingAmount(val known: BigDecimal, val unknown: Int) {
    val complete get() = unknown == 0
}

internal data class BudgetUsage(val limit: BigDecimal, val used: SpendingAmount?) {
    val remaining: BigDecimal? get() = used?.takeIf { it.complete }?.let { limit - it.known }
}

internal data class SpendingReport(
    val report: Report,
    val paid: Map<String?, SpendingAmount>,
    val amortized: Map<String?, SpendingAmount>,
) {
    val months by lazy { Reports.trend(report.days, monthly = true) }
    val totalPaid = SpendingAmount(report.totalPaid, report.unknownCashCount).takeIf { report.payments.isNotEmpty() }
    val totalAmortized = SpendingAmount(report.totalAmortized, report.unknownCostCount)
        .takeIf { report.items.isNotEmpty() || report.unknownCostCount > 0 }

    fun usage(budget: Budget, fx: FxSettings): BudgetUsage {
        val category = budget.category
        val used = when (budget.basis) {
            BudgetBasis.PAID -> if (category == null) totalPaid else paid[category.id]
            BudgetBasis.AMORTIZED -> if (category == null) totalAmortized else amortized[category.id]
        }
        return BudgetUsage(fx.display(budget.limit.base.toBigDecimal()), used)
    }
}

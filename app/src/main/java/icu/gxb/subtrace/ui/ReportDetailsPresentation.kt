package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.Report
import icu.gxb.subtrace.domain.ReportExpenseKind
import icu.gxb.subtrace.domain.ReportItem
import icu.gxb.subtrace.domain.ReportPayment
import icu.gxb.subtrace.domain.ReportService
import java.math.BigDecimal

internal fun Report.currency(amount: BigDecimal, unknownCount: Int = 0): String =
    reportAmountText(amount, baseCurrency, unknownCount > 0)

internal fun ReportService.intervalText(): String {
    val interval = start?.let { servicePeriodText(it, end) } ?: "${dateText(requireNotNull(end))} 到期"
    return if (lifetime) "终身权益 · $interval" else interval
}

internal fun ReportItem.supportingText(report: Report): String {
    val share = this.share?.let { " · ${decimalText(it.movePointRight(2))}%" }.orEmpty()
    val calendarDaily = if (unknownCount > 0 || report.coveredDays == 0L) "—" else report.currency(daily)
    val service = if (kind == ReportExpenseKind.SERVICE && serviceDays != null)
        " · 服务 $serviceDays 天 · 服务日均 ${serviceDaily?.let { report.currency(it) } ?: "—"}" else ""
    val reasons = unknownReasons.joinToString("、").takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()
    return "$category · 日均 $calendarDaily$service$share$reasons"
}

internal fun ReportPayment.supportingText(report: Report): String {
    val date = dateText(day)
    val event = if (movementLabel == "付款") date else "$movementLabel · $date"
    val original = when {
        !originalKnown -> "原币金额未知"
        partialPurchase -> "整单 ${displayAmount(amount, currency)}"
        currency != report.baseCurrency -> displayAmount(amount, currency)
        else -> null
    }
    val excluded = if (partialPurchase)
        "未计入 ${reportAmountText(excludedBase, report.baseCurrency, excludedUnknown)}" else null
    val pending = if (pendingUnknown || pendingBase.signum() != 0) {
        val amountText = reportAmountText(pendingBase, report.baseCurrency, pendingUnknown && pendingBase.signum() == 0)
        val attribution = if (pendingUnknown && pendingBase.signum() != 0) "（归属未知）" else ""
        "待分摊 $amountText$attribution"
    } else null
    val reasons = unknownReasons.joinToString("、").takeIf(String::isNotBlank)
    return listOfNotNull(event, original, excluded, pending, reasons).joinToString(" · ")
}

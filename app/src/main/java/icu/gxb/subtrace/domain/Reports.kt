package icu.gxb.subtrace.domain

import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVPrinter
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency

private val currencyDigits = Currency.getAvailableCurrencies().associate { it.currencyCode to it.defaultFractionDigits }

internal fun currencyFractionDigits(code: String): Int = currencyDigits[code]?.takeIf { it >= 0 } ?: 2

data class Report(
    val startDay: Long,
    val endExclusive: Long,
    val totalAmortized: BigDecimal,
    val totalPaid: BigDecimal,
    val dailyAverage: BigDecimal,
    val trend: List<ReportBucket>,
    val categories: List<ReportCategory>,
    val items: List<ReportItem>,
    val payments: List<ReportPayment>,
    val days: List<ReportDay>,
    val baseCurrency: String,
    val unallocated: BigDecimal,
    val services: List<ReportService>,
    val unknownCashCount: Int = 0,
    val unknownCostCount: Int = 0,
    val unknownExchangeCount: Int = 0,
    val unknownAllocationCount: Int = 0,
    val lifetime: BigDecimal = BigDecimal.ZERO,
    val hasLifetimeCosts: Boolean = false,
    val lifetimeUnknownCount: Int = 0,
    val unallocatedUnknownCount: Int = 0,
    val lifetimeItems: List<ReportItem> = emptyList(),
    val serviceDaily: List<ReportServiceDaily> = emptyList(),
    val coverageStart: Long? = startDay.takeIf { endExclusive > startDay },
    val coverageEndExclusive: Long? = endExclusive.takeIf { endExclusive > startDay },
) {
    val coveredDays: Long get() = if (coverageStart == null || coverageEndExclusive == null) 0 else coverageEndExclusive - coverageStart
}

data class ReportServiceDaily(val subscriptionId: String, val name: String, val days: Long?, val daily: BigDecimal?, val cost: BigDecimal)

data class ReportService(val subscriptionId: String, val name: String, val start: Long?, val end: Long?, val lifetime: Boolean = false,
    val category: String = "未分类")

data class ReportDay(val day: Long, val amortized: BigDecimal, val paid: BigDecimal, val hasCost: Boolean = false,
    val unknownCost: Boolean = false, val unknownCash: Boolean = false, val covered: Boolean = true,
    val hasCash: Boolean = paid.signum() != 0 || unknownCash)

data class ReportBucket(
    val startDay: Long,
    val endExclusive: Long,
    val label: String,
    val amortized: BigDecimal,
    val paid: BigDecimal,
    val unknownCost: Boolean = false,
    val unknownCash: Boolean = false,
    val coveredDays: Long = endExclusive - startDay,
    val hasCostRecords: Boolean = amortized.signum() != 0 || unknownCost,
    val hasCashRecords: Boolean = paid.signum() != 0 || unknownCash,
) {
    val hasAmounts: Boolean get() = hasCostRecords || hasCashRecords
}

data class ReportCategory(val name: String, val cost: BigDecimal, val share: BigDecimal?, val id: String?, val unknownCount: Int = 0)

enum class ReportExpenseKind(val label: String) {
    SERVICE("订阅"), LOSS("权益损失"), REFUND_ADJUSTMENT("退款调整"), EXCHANGE_ADJUSTMENT("汇兑调整"), LIFETIME("终身权益"),
}

data class ReportItem(
    val id: String,
    val name: String,
    val category: String,
    val cost: BigDecimal,
    val daily: BigDecimal,
    val share: BigDecimal?,
    val planName: String?,
    val upgradeLoss: Boolean,
    val categoryId: String?,
    val unknownCount: Int = 0,
    val serviceDays: Long? = null,
    val serviceDaily: BigDecimal? = null,
    val kind: ReportExpenseKind = if (upgradeLoss) ReportExpenseKind.LOSS else ReportExpenseKind.SERVICE,
    val planId: String? = null,
    val unknownReasons: List<String> = emptyList(),
)

data class ReportPayment(
    val day: Long,
    val name: String,
    val amount: BigDecimal,
    val currency: String,
    val amountBase: BigDecimal,
    val paymentId: String? = null,
    val bundleId: String? = null,
    val refundOfPaymentId: String? = null,
    val factId: String? = null,
    val originalKnown: Boolean = true,
    val unknownCount: Int = 0,
    val partialPurchase: Boolean = false,
    val excludedBase: BigDecimal = BigDecimal.ZERO,
    val pendingBase: BigDecimal = BigDecimal.ZERO,
    val pendingUnknown: Boolean = false,
    val excludedUnknown: Boolean = false,
    val merchantWithdrawal: Boolean = false,
    val merchantDeposit: Boolean = false,
    val unknownReasons: List<String> = emptyList(),
) {
    val movementLabel: String get() = when {
        merchantWithdrawal -> "提取商户余额"
        merchantDeposit -> "商户预存"
        refundOfPaymentId != null -> "退款"
        else -> "付款"
    }
}

object Reports {
    fun calculate(input: LedgerState, startDay: Long, endExclusive: Long): Report {
        require(endExclusive >= startDay) { "报表结束日期必须晚于开始日期" }
        val state = Billing.retainReceiptFacts(input).withCategoryIdentities()
        val dayCount = Math.toIntExact(endExclusive - startDay)
        val activeSubscriptions = state.subscriptions.filterValues { it.includedInReports }
        val paymentsBySubscription = state.payments.values.groupBy(Payment::subscriptionId)
        val periodsBySubscription = activeSubscriptions.mapValues { (id, subscription) ->
            PlanPeriods(subscription, paymentsBySubscription[id].orEmpty())
        }
        val groupedMembers = state.payments.values.filter { it.bundleId != null }.groupBy(Payment::bundleId)
        var unallocated = BigDecimal.ZERO
        val payments = buildList {
            fun addRefund(id: String, day: Long?, money: Money?, name: String, bundleId: String? = null) {
                if (day == null || money == null || day !in startDay until endExclusive) return
                add(ReportPayment(day, name, -money.amount.toBigDecimal(), money.currency,
                    -state.fx.display(money.base.toBigDecimal()), paymentId = id.takeIf { bundleId == null },
                    bundleId = bundleId, refundOfPaymentId = id))
            }
            for (payment in state.payments.values) {
                if (payment.source == PaymentSource.BUNDLE) continue
                val subscription = activeSubscriptions[payment.subscriptionId] ?: continue
                val plan = periodsBySubscription.getValue(subscription.id).name(payment)
                val name = planLabel(subscription.name, plan)
                addRefund(payment.id, payment.refundDay, payment.refund, name)
                val paidDay = payment.paidDay ?: continue
                if (paidDay !in startDay until endExclusive) continue
                val original = payment.amount ?: payment.refund?.takeIf { payment.refundDay == null } ?: continue
                val net = if (payment.refundDay != null) original.base.toBigDecimal() else Billing.paidNet(payment)
                add(ReportPayment(
                    day = paidDay,
                    name = name,
                    amount = original.amount.toBigDecimal().let { if (payment.amount == null) -it else it },
                    currency = original.currency,
                    amountBase = state.fx.display(net),
                    paymentId = payment.id,
                ))
            }
            fun addPurchase(bundle: Bundle, refund: BigDecimal, pending: BigDecimal) {
                if (bundle.paidDay !in startDay until endExclusive) return
                unallocated += pending
                add(ReportPayment(bundle.paidDay, bundle.name, bundle.total.amount.toBigDecimal(),
                    bundle.total.currency, state.fx.display(bundle.total.base.toBigDecimal() - refund), bundleId = bundle.id))
            }
            for (bundle in state.bundles.values) {
                val members = groupedMembers[bundle.id].orEmpty()
                addPurchase(bundle, members.filter { it.refundDay == null }.sumOf { it.refundedBase.toBigDecimal() }, Billing.unallocated(bundle, members))
                for (member in members) addRefund(member.id, member.refundDay, member.refund, bundle.name, bundleId = bundle.id)
            }
            for (receipt in state.bundleReceipts.values) {
                val members = receipt.members.values
                val refund = members.filter { it.refundDay == null }.sumOf { it.refundedBase.toBigDecimal() }
                addPurchase(receipt.bundle, refund, Billing.receiptUnallocated(receipt))
                for ((id, member) in receipt.members) addRefund(id, member.refundDay, member.refund, receipt.bundle.name, bundleId = receipt.bundle.id)
            }
        }.sortedWith(compareBy(ReportPayment::day, ReportPayment::name))
        val groupedPaid = payments.groupBy(ReportPayment::day).mapValues { (_, rows) -> rows.sumOf(ReportPayment::amountBase) }

        val amortizedByDay = Array(dayCount) { BigDecimal.ZERO }
        val recordedDays = BooleanArray(dayCount)
        data class Group(val subscription: Subscription, val plan: String?, val loss: Boolean)
        val costs = mutableMapOf<Group, BigDecimal>()
        for (subscription in activeSubscriptions.values) {
            val segments = periodsBySubscription.getValue(subscription.id).costs().segments
            for (segment in segments) {
                val from = maxOf(startDay, segment.startDay)
                val to = minOf(endExclusive, segment.endDay)
                if (to <= from) continue
                val daily = state.fx.display(segment.daily)
                val canonicalPortion = segment.amountBetween(from, to)
                val portion = state.fx.display(canonicalPortion)
                for (day in from until to - 1) {
                    val index = (day - startDay).toInt()
                    recordedDays[index] = true
                    amortizedByDay[index] += daily
                }
                val last = (to - 1 - startDay).toInt()
                recordedDays[last] = true
                amortizedByDay[last] += portion - daily.multiply((to - from - 1).toBigDecimal())
                val group = Group(subscription, segment.planName, segment.upgradeLoss)
                costs[group] = (costs[group] ?: BigDecimal.ZERO) + portion
            }
        }

        val totalAmortized = costs.values.sumOf { it }
        val sharesAvailable = totalAmortized.signum() > 0 && costs.values.none { it.signum() < 0 }
        fun share(cost: BigDecimal) = if (sharesAvailable) ratio(cost, totalAmortized) else null
        val items = costs.map { (group, cost) ->
            val subscription = group.subscription
            ReportItem(
                id = subscription.id,
                name = planLabel(subscription.name, group.plan) + if (group.loss) " · 升级未抵扣成本" else "",
                category = subscription.categoryId?.let { state.categories.getValue(it).displayName } ?: "未分类",
                categoryId = subscription.categoryId,
                cost = cost,
                daily = ratio(cost, dayCount.toBigDecimal()),
                share = share(cost),
                planName = group.plan,
                upgradeLoss = group.loss,
            )
        }.sortedWith(compareByDescending(ReportItem::cost).thenBy(ReportItem::name).thenBy(ReportItem::id))
        val categories = items.groupBy(ReportItem::categoryId).map { (id, rows) ->
            val cost = rows.sumOf(ReportItem::cost)
            ReportCategory(rows.first().category, cost, share(cost), id)
        }.sortedWith(compareByDescending(ReportCategory::cost).thenBy(ReportCategory::name))

        val days = List(dayCount) { index ->
            val day = startDay + index
            ReportDay(day, amortizedByDay[index], groupedPaid[day] ?: BigDecimal.ZERO, recordedDays[index], hasCash = day in groupedPaid)
        }
        val services = if (items.isEmpty() && payments.isEmpty()) buildList {
            fun inPeriod(begin: Long, end: Long?, onlyExpiry: Boolean) =
                (begin < endExclusive && (end == null || end > maxOf(startDay, begin))) ||
                    (onlyExpiry && end != null && end in startDay until endExclusive)
            for (subscription in activeSubscriptions.values) {
                val periods = periodsBySubscription.getValue(subscription.id)
                for (entry in periods.rows) {
                    val end = periods.end(entry)
                    if (inPeriod(entry.startDay, end, entry.onlyExpiry)) {
                        add(ReportService(subscription.id, planLabel(subscription.name, periods.name(entry)),
                            entry.startDay.takeUnless { entry.onlyExpiry }, end, entry.lifetime))
                    }
                }
                periods.enteredEnd()?.let { end ->
                    if (inPeriod(subscription.startDay, end, true)) {
                        add(ReportService(subscription.id, subscription.name, null, end))
                    }
                }
            }
        }.sortedBy(ReportService::end) else emptyList()

        return Report(
            startDay = startDay,
            endExclusive = endExclusive,
            totalAmortized = totalAmortized,
            totalPaid = payments.sumOf(ReportPayment::amountBase),
            dailyAverage = ratio(totalAmortized, dayCount.toBigDecimal()),
            trend = trend(days),
            categories = categories,
            items = items,
            payments = payments,
            days = days,
            baseCurrency = state.fx.baseCurrency,
            unallocated = state.fx.display(unallocated),
            services = services,
        )
    }

    private fun planLabel(name: String, plan: String?): String =
        if (plan.isNullOrBlank() || plan == name) name else "$name · $plan"

    fun itemsCsv(report: Report): String = csv(
        listOf("名称", "类型", "分类", "摊销成本（${report.baseCurrency}）", "日均（${report.baseCurrency}）", "占比%", "金额状态",
            "服务日数", "服务日均（${report.baseCurrency}）", "占比口径", "终身费用（${report.baseCurrency}）", "服务起始日", "到期日", "报表有效日数", "金额待确认原因"),
        (report.items + report.lifetimeItems).map { item ->
            val lifetime = item.kind == ReportExpenseKind.LIFETIME
            val known = item.cost.takeIf { item.unknownCount == 0 || it.signum() != 0 }?.csvAmount(report.baseCurrency).orEmpty()
            listOf(item.name, item.kind.label, item.category, known.takeUnless { lifetime }.orEmpty(),
                item.daily.takeIf { item.unknownCount == 0 && !lifetime && report.coveredDays > 0 }?.csvAmount(report.baseCurrency).orEmpty(),
                item.share?.let { it.movePointRight(2).setScale(2, RoundingMode.HALF_UP).toPlainString() }.orEmpty(),
                amountStatus(item.unknownCount, item.cost), item.serviceDays?.toString().orEmpty(), item.serviceDaily?.csvAmount(report.baseCurrency).orEmpty(),
                if (item.share == null) "" else if (report.unknownCostCount > 0) "已知部分" else "全部", known.takeIf { lifetime }.orEmpty(), "", "", report.coveredDays.toString(), item.unknownReasons.joinToString("、"))
        } + report.services.map { service ->
            listOf(service.name, "权益日期", service.category, "", "", "", "权益日期声明", "", "", "", "",
                service.start?.let { LocalDate.ofEpochDay(it).toString() }.orEmpty(), service.end?.let { LocalDate.ofEpochDay(it).toString() }.orEmpty(), report.coveredDays.toString(), "")
        },
    )

    fun paymentsCsv(report: Report): String = csv(
        listOf("日期", "名称", "原币金额", "币种", "折算主币金额（${report.baseCurrency}）", "金额状态", "归属范围",
            "未计入份额（${report.baseCurrency}）", "未计入份额状态", "待分摊余额（${report.baseCurrency}）", "余额归属状态", "流水标识", "资金变动类型", "金额待确认原因"),
        report.payments.map { payment ->
            listOf(
                LocalDate.ofEpochDay(payment.day).toString(),
                payment.name,
                payment.amount.takeIf { payment.originalKnown }?.csvAmount(payment.currency).orEmpty(),
                payment.currency,
                payment.amountBase.takeIf { payment.unknownCount == 0 || it.signum() != 0 }?.csvAmount(report.baseCurrency).orEmpty(),
                amountStatus(payment.unknownCount, payment.amountBase),
                if (payment.partialPurchase) "部分成员" else "全部",
                payment.excludedBase.takeIf { payment.partialPurchase && (!payment.excludedUnknown || it.signum() != 0) }?.csvAmount(report.baseCurrency).orEmpty(),
                if (payment.partialPurchase) amountStatus(if (payment.excludedUnknown) 1 else 0, payment.excludedBase) else "",
                payment.pendingBase.takeIf { it.signum() != 0 }?.csvAmount(report.baseCurrency).orEmpty(),
                if (payment.pendingUnknown) "归属未知" else "",
                payment.factId.orEmpty(),
                payment.movementLabel,
                payment.unknownReasons.joinToString("、"),
            )
        },
    )

    private fun amountStatus(unknownCount: Int, known: BigDecimal): String = when {
        unknownCount == 0 -> "已知"
        known.signum() == 0 -> "未知"
        else -> "部分已知"
    }

    internal fun trend(days: List<ReportDay>, monthly: Boolean = false): List<ReportBucket> {
        val grouped = when {
            !monthly && days.size <= 62 -> days.groupBy { LocalDate.ofEpochDay(it.day).toString() }
            !monthly && days.size <= 210 -> days.chunked(7).associateBy { LocalDate.ofEpochDay(it.first().day).toString() }
            else -> days.groupBy { YearMonth.from(LocalDate.ofEpochDay(it.day)).toString() }
        }
        return grouped.map { (label, bucket) ->
            ReportBucket(bucket.first().day, bucket.last().day + 1, label,
                bucket.sumOf(ReportDay::amortized), bucket.sumOf(ReportDay::paid), bucket.any(ReportDay::unknownCost), bucket.any(ReportDay::unknownCash),
                bucket.count { it.covered }.toLong(), bucket.any { it.hasCost }, bucket.any { it.hasCash })
        }
    }

    private fun ratio(numerator: BigDecimal, denominator: BigDecimal): BigDecimal {
        return if (denominator.signum() == 0) BigDecimal.ZERO else numerator.divide(denominator, MathContext.DECIMAL128)
    }

    private fun BigDecimal.csvAmount(currency: String): String = setScale(currencyFractionDigits(currency), RoundingMode.HALF_UP).toPlainString()

    private fun csv(headers: List<String>, rows: List<List<String>>): String = buildString {
        append('\uFEFF')
        CSVPrinter(this, CSVFormat.RFC4180).use { printer ->
            printer.printRecord(headers)
            for (row in rows) printer.printRecord(row)
        }
    }
}

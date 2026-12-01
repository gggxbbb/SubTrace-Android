package com.gggxbbb.subtrace.domain

import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVPrinter
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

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
)

data class ReportDay(val day: Long, val amortized: BigDecimal, val paid: BigDecimal)

data class ReportBucket(val label: String, val amortized: BigDecimal, val paid: BigDecimal)

data class ReportCategory(val name: String, val cost: BigDecimal, val share: BigDecimal)

data class ReportItem(
    val id: String,
    val name: String,
    val category: String,
    val cost: BigDecimal,
    val daily: BigDecimal,
    val share: BigDecimal,
)

data class ReportPayment(
    val day: Long,
    val name: String,
    val amount: BigDecimal?,
    val currency: String,
    val amountBase: BigDecimal,
)

object Reports {
    @Suppress("UNUSED_PARAMETER")
    fun calculate(state: LedgerState, startDay: Long, endExclusive: Long, today: Long): Report {
        require(endExclusive >= startDay) { "报表结束日期必须晚于开始日期" }
        val dayCount = Math.toIntExact(endExclusive - startDay)
        val activeSubscriptions = state.subscriptions.filterValues { it.status != SubscriptionStatus.ARCHIVED }
        val paymentsBySubscription = state.payments.values.groupBy(Payment::subscriptionId)
        val groupedPaid = mutableMapOf<Long, BigDecimal>()
        val payments = buildList {
            for (payment in state.payments.values) {
                val subscription = activeSubscriptions[payment.subscriptionId] ?: continue
                if (payment.paidDay !in startDay until endExclusive) continue
                val net = Billing.paidNet(payment)
                groupedPaid.merge(payment.paidDay, net, BigDecimal::add)
                add(ReportPayment(
                    day = payment.paidDay,
                    name = subscription.name,
                    amount = payment.amount?.amount?.toBigDecimal(),
                    currency = payment.amount?.currency.orEmpty(),
                    amountBase = net,
                ))
            }
        }.sortedWith(compareBy(ReportPayment::day, ReportPayment::name))

        val amortizedByDay = Array(dayCount) { BigDecimal.ZERO }
        val costsBySubscription = activeSubscriptions.values.mapNotNull { subscription ->
            var cost = BigDecimal.ZERO
            val segments = Billing.costSegments(
                subscription,
                paymentsBySubscription[subscription.id].orEmpty(),
                startDay,
                endExclusive,
            )
            for (segment in segments) {
                val from = maxOf(startDay, segment.startDay)
                val to = minOf(endExclusive, segment.endDay)
                if (to <= from || segment.net.signum() == 0) continue
                val daily = segment.daily
                val portion = if (from == segment.startDay && to == segment.endDay) {
                    segment.net
                } else {
                    daily.multiply((to - from).toBigDecimal())
                }
                for (day in from until to - 1) {
                    val index = (day - startDay).toInt()
                    amortizedByDay[index] += daily
                }
                amortizedByDay[(to - 1 - startDay).toInt()] += portion - daily.multiply((to - from - 1).toBigDecimal())
                cost += portion
            }
            if (cost.signum() == 0) null else subscription to cost
        }

        val totalAmortized = costsBySubscription.sumOf { (_, cost) -> cost }
        val shareDenominator = totalAmortized.max(BigDecimal.ZERO)
        val items = costsBySubscription.map { (subscription, cost) ->
            ReportItem(
                id = subscription.id,
                name = subscription.name,
                category = subscription.category.ifBlank { "未分类" },
                cost = cost,
                daily = ratio(cost, dayCount.toBigDecimal()),
                share = ratio(cost, shareDenominator),
            )
        }.sortedWith(compareByDescending(ReportItem::cost).thenBy(ReportItem::name).thenBy(ReportItem::id))
        val categories = items.groupBy(ReportItem::category).map { (name, rows) ->
            val cost = rows.sumOf(ReportItem::cost)
            ReportCategory(name, cost, ratio(cost, shareDenominator))
        }.sortedWith(compareByDescending(ReportCategory::cost).thenBy(ReportCategory::name))

        val days = List(dayCount) { index ->
            val day = startDay + index
            ReportDay(day, amortizedByDay[index], groupedPaid[day] ?: BigDecimal.ZERO)
        }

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
        )
    }

    fun itemsCsv(report: Report): String = csv(
        listOf("名称", "类型", "分类", "摊销成本", "日均", "占比%"),
        report.items.map { item ->
            listOf(item.name, "订阅", item.category, item.cost.csvAmount(), item.daily.csvAmount(), item.share.movePointRight(2).csvAmount())
        },
    )

    fun paymentsCsv(report: Report): String = csv(
        listOf("日期", "名称", "原币金额", "币种", "折算主币金额"),
        report.payments.map { payment ->
            listOf(
                LocalDate.ofEpochDay(payment.day).toString(),
                payment.name,
                payment.amount?.csvAmount().orEmpty(),
                payment.currency,
                payment.amountBase.csvAmount(),
            )
        },
    )

    private fun trend(days: List<ReportDay>): List<ReportBucket> {
        val grouped = when {
            days.size <= 62 -> days.groupBy { LocalDate.ofEpochDay(it.day).toString() }
            days.size <= 210 -> days.chunked(7).associateBy { LocalDate.ofEpochDay(it.first().day).toString() }
            else -> days.groupBy { YearMonth.from(LocalDate.ofEpochDay(it.day)).toString() }
        }
        return grouped.map { (label, bucket) ->
            ReportBucket(label, bucket.sumOf(ReportDay::amortized), bucket.sumOf(ReportDay::paid))
        }
    }

    private fun ratio(numerator: BigDecimal, denominator: BigDecimal): BigDecimal {
        return if (denominator.signum() == 0) BigDecimal.ZERO else numerator.divide(denominator, MathContext.DECIMAL128)
    }

    private fun BigDecimal.csvAmount(): String = setScale(2, RoundingMode.HALF_UP).toPlainString()

    private fun csv(headers: List<String>, rows: List<List<String>>): String = buildString {
        append('\uFEFF')
        CSVPrinter(this, CSVFormat.RFC4180).use { printer ->
            printer.printRecord(headers)
            for (row in rows) printer.printRecord(row)
        }
    }
}

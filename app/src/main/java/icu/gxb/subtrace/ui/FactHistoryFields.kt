package icu.gxb.subtrace.ui

import icu.gxb.subtrace.data.LedgerFactHistoryRecord
import icu.gxb.subtrace.data.eventlog.CoverageKind
import icu.gxb.subtrace.data.eventlog.CreditSource
import icu.gxb.subtrace.data.eventlog.LedgerEventCodec
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.MerchantCredit
import icu.gxb.subtrace.data.eventlog.MerchantExpire
import icu.gxb.subtrace.data.eventlog.MerchantSpend
import icu.gxb.subtrace.data.eventlog.MerchantWithdraw
import icu.gxb.subtrace.data.eventlog.PauseMode
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.RefundPurpose
import icu.gxb.subtrace.data.eventlog.SubscriptionMerge
import icu.gxb.subtrace.data.eventlog.SubscriptionSplit
import icu.gxb.subtrace.data.eventlog.screenUnit

internal fun recordedAmountText(amount: RecordedAmount): String = when (amount) {
    is RecordedAmount.Known -> displayAmount(amount.value.number, amount.currency.value)
    RecordedAmount.UserUnknown -> "金额未知"
    RecordedAmount.Pending -> "金额待确认"
}

internal fun refundPurposeText(purpose: RefundPurpose): String = when (purpose) {
    RefundPurpose.PRICE_REDUCTION -> "价格调整"
    RefundPurpose.EARLY_END -> "提前结束权益"
    RefundPurpose.PAST_SERVICE -> "已享受服务退款"
    RefundPurpose.MERCHANT_BALANCE -> "退款转商户余额"
    RefundPurpose.MERCHANT_WITHDRAWAL -> "提取商户余额"
}

internal fun creditSourceText(source: CreditSource): String = when (source) {
    CreditSource.PREDEPOSIT -> "实际预存"
    CreditSource.REFUND -> "退款转余额"
    CreditSource.GIFT -> "商户赠金"
}

internal fun pauseModeText(mode: PauseMode): String = when (mode) {
    PauseMode.EXTEND -> "暂停服务和摊销，服务顺延"
    PauseMode.FREEZE -> "暂停服务，期限与摊销继续"
}

internal fun factHistoryTitle(record: LedgerFactHistoryRecord): String = when (val payload = LedgerEventCodec.decode(record.event)) {
    is LedgerEventPayload.EntitlementTrial -> "试用权益"
    is LedgerEventPayload.EntitlementGrace -> "宽限期"
    is LedgerEventPayload.EntitlementGrant -> when (payload.coverage) {
        CoverageKind.ADDON -> "附加权益"
        CoverageKind.PARALLEL -> "并行权益"
        CoverageKind.PRIMARY -> "服务权益"
    }
    is LedgerEventPayload.EntitlementPause -> "暂停权益"
    is LedgerEventPayload.EntitlementResume -> "恢复权益"
    is LedgerEventPayload.EntitlementEnd -> "结束权益"
    is LedgerEventPayload.PlanSchedule -> "套餐计费规则"
    is LedgerEventPayload.RenewalCancel -> "取消自动续费"
    is LedgerEventPayload.RenewalResume -> "恢复自动续费"
    is LedgerEventPayload.CashPay -> "实际付款"
    is LedgerEventPayload.CashRefund -> "退款"
    is MerchantCredit -> "商户余额"
    is MerchantSpend -> "使用商户余额"
    is MerchantExpire -> "商户余额失效"
    is MerchantWithdraw -> "提取商户余额"
    is SubscriptionMerge -> "合并订阅"
    is SubscriptionSplit -> "拆分订阅"
    else -> error("不支持的历史事件类型")
}

internal fun factHistoryFields(record: LedgerFactHistoryRecord): Map<String, String> = buildMap {
    record.planName?.let { put("套餐", it) }
    when (val payload = LedgerEventCodec.decode(record.event)) {
        is SubscriptionMerge -> {
            put("生效日期", payload.on.value)
            put("原订阅名称", payload.aliases.joinToString("、"))
            put("移交记录", "权益 ${payload.entitlements.size} 项 · 付款 ${payload.cash.size} 笔 · 余额 ${payload.credits.size} 批")
        }
        is SubscriptionSplit -> {
            put("生效日期", payload.on.value)
            put("移交记录", "权益 ${payload.entitlements.size} 项 · 付款 ${payload.cash.size} 笔 · 余额 ${payload.credits.size} 批")
        }
        is LedgerEventPayload.EntitlementTrial -> {
            put("开始日期", payload.start.value); put("试用结束日", payload.end.value)
            payload.firstChargeDate?.let { put("预计首次扣款日", it.value) }
            payload.firstCharge?.let { put("预计首次扣款金额", recordedAmountText(it)) }
        }
        is LedgerEventPayload.EntitlementGrace -> {
            put("开始日期", payload.start.value); put("宽限期结束日", payload.end.value); put("成本状态", recordedAmountText(payload.amount))
        }
        is LedgerEventPayload.EntitlementGrant -> {
            put("开始日期", payload.start.value); put("结束日期", payload.end?.value.orEmpty())
            payload.declaredAmount?.let { put("成本状态", recordedAmountText(it)) }
        }
        is LedgerEventPayload.EntitlementPause -> {
            put("暂停日期", payload.start.value); put("计划恢复日期", payload.end.value); put("暂停方式", pauseModeText(payload.mode))
        }
        is LedgerEventPayload.EntitlementResume -> put("恢复日期", payload.on.value)
        is LedgerEventPayload.EntitlementEnd -> put("实际结束日", payload.on.value)
        is LedgerEventPayload.PlanSchedule -> {
            put("生效日期", payload.from.value); put("计费周期", cycleFrequency(payload.term.unit.screenUnit(), payload.term.count))
        }
        is LedgerEventPayload.RenewalCancel -> put("生效日期", payload.effective.value)
        is LedgerEventPayload.RenewalResume -> put("生效日期", payload.effective.value)
        is LedgerEventPayload.CashPay -> {
            put("付款日期", payload.on.value); put("实付原币", recordedAmountText(payload.amount))
            payload.pendingReminder?.let { put("补录提醒日期", it.value) }
        }
        is LedgerEventPayload.CashRefund -> {
            put("退款日期", payload.on.value); put("退款原币", recordedAmountText(payload.amount)); put("退款用途", refundPurposeText(payload.purpose))
            payload.principalReduction?.let { put("原币退款本金", it.value) }
            payload.confirmedExchangeDifference?.let { put("确认的账本汇兑差额", it.value) }
        }
        is MerchantCredit -> {
            put("登记日期", payload.on.value); put("原币金额", recordedAmountText(payload.amount)); put("余额来源", creditSourceText(payload.source))
            payload.expires?.let { put("失效日期", it.value) }
        }
        is MerchantSpend -> { put("消费日期", payload.on.value); put("消费原币", recordedAmountText(payload.amount)) }
        is MerchantExpire -> put("失效日期", payload.on.value)
        is MerchantWithdraw -> {
            put("提取日期", payload.on.value); put("提取原币", recordedAmountText(payload.amount))
            payload.principalReduction?.let { put("原余额本金", it.value) }
            payload.confirmedExchangeDifference?.let { put("确认的账本汇兑差额", it.value) }
        }
        else -> error("不支持的历史事件类型")
    }
    put("事件身份", record.event.id)
}

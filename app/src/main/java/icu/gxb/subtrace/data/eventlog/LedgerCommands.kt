package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.Money
import java.math.BigDecimal

internal data class CashDraft(
    val paidDay: Long,
    val original: RecordedAmount,
    val booked: Money? = null,
    val pendingReminderDay: Long? = null,
    val source: CashSource = CashSource.MANUAL,
    val note: String = "",
) {
    init {
        require(booked == null || original == RecordedAmount.Known(DecimalValue(booked.amount), CurrencyCode(booked.currency))) { "付款原币与入账依据不一致" }
        require(pendingReminderDay == null || original == RecordedAmount.Pending && pendingReminderDay >= paidDay) { "金额补录提醒日期无效" }
    }
}

internal enum class ServiceRegistrationKind { TRIAL, GRACE, ADDON, PARALLEL, SWITCH }

internal fun CompiledLedger.refundPrincipal(payment: LedgerCash, returned: RecordedAmount, explicit: DecimalValue?, refund: LedgerId): LedgerValue {
    val original = payment.original as? RecordedAmount.Known
    val principal = explicit?.number ?: (returned as? RecordedAmount.Known)?.takeIf { it.currency == original?.currency }?.value?.number
    if (original == null || principal == null) return LedgerValue.unknown(refund, UnknownReason.PENDING)
    val already = facts.activeFacts.takeWhile { it.id != refund }.mapNotNull { it.payload as? LedgerEventPayload.CashRefund }.filter { it.payment == payment.id }.mapNotNull {
        it.principalReduction?.number ?: (it.amount as? RecordedAmount.Known)?.takeIf { amount -> amount.currency == original.currency }?.value?.number
    }.fold(BigDecimal.ZERO, BigDecimal::add)
    return principalPortion(payment.value, original.value.number, already, already + principal)
}

internal fun CompiledLedger.withdrawPrincipal(credit: LedgerMerchantBalance, returned: RecordedAmount, explicit: DecimalValue?, day: Long): LedgerValue {
    val original = requireNotNull(credit.original as? RecordedAmount.Known) { "请先确认商户余额原币本金" }
    val principal = requireNotNull(explicit?.number ?: (returned as? RecordedAmount.Known)?.takeIf { it.currency == original.currency }?.value?.number) { "请填写原币提取本金" }
    val before = facts.activeFacts.mapNotNull { fact ->
        when (val payload = fact.payload) {
            is MerchantSpend -> (payload.amount as? RecordedAmount.Known)?.value?.number?.takeIf { payload.credit == credit.id && payload.on.day.toEpochDay() <= day }
            is MerchantWithdraw -> (payload.principalReduction?.number ?: (payload.amount as? RecordedAmount.Known)?.value?.number)
                ?.takeIf { payload.credit == credit.id && payload.on.day.toEpochDay() <= day }
            else -> null
        }
    }.fold(BigDecimal.ZERO, BigDecimal::add)
    return principalPortion(credit.principal, original.value.number, before, before + principal)
}

internal sealed interface LedgerCommand {
    val subscription: LedgerId

    data class RegisterService(
        override val subscription: LedgerId,
        val entitlement: LedgerId,
        val kind: ServiceRegistrationKind,
        val planName: String,
        val start: Long,
        val end: Long,
        val cash: CashDraft? = null,
        val free: Boolean = false,
        val firstChargeDay: Long? = null,
        val firstCharge: RecordedAmount.Known? = null,
        val convertsTo: String? = null,
        val replaces: List<LedgerId> = emptyList(),
        val term: BillingPeriod? = null,
    ) : LedgerCommand

    data class Pause(override val subscription: LedgerId, val entitlement: LedgerId, val start: Long, val end: Long,
        val mode: PauseMode, val shiftFollowing: Boolean) : LedgerCommand

    data class Resume(override val subscription: LedgerId, val pause: LedgerId, val day: Long, val shiftFollowing: Boolean) : LedgerCommand

    data class End(override val subscription: LedgerId, val entitlement: LedgerId, val day: Long) : LedgerCommand

    data class SchedulePlan(override val subscription: LedgerId, val planName: String, val day: Long, val term: BillingPeriod) : LedgerCommand

    data class Renewal(override val subscription: LedgerId, val day: Long, val enabled: Boolean) : LedgerCommand

    data class MergeSubscriptions(override val subscription: LedgerId, val target: LedgerId, val day: Long,
        val useSourceCategory: Boolean) : LedgerCommand

    data class SplitSubscription(override val subscription: LedgerId, val target: LedgerId, val name: String, val day: Long,
        val entitlements: List<LedgerId>, val cash: List<LedgerId>, val credits: List<LedgerId>) : LedgerCommand

    data class CorrectCash(override val subscription: LedgerId, val cash: LedgerId, val change: CashDraft) : LedgerCommand

    data class Refund(override val subscription: LedgerId, val payment: LedgerId, val entitlement: LedgerId?, val refund: LedgerId,
        val returned: CashDraft, val purpose: RefundPurpose, val principalReduction: DecimalValue? = null,
        val confirmExchangeDifference: Boolean = false, val actualEnd: Long? = null, val balanceExpiry: Long? = null,
        val correcting: Boolean = false) : LedgerCommand

    data class AddCredit(override val subscription: LedgerId, val credit: LedgerId, val amount: CashDraft,
        val source: CreditSource, val expiry: Long?) : LedgerCommand

    data class SpendCredit(override val subscription: LedgerId, val credit: LedgerId, val entitlement: LedgerId,
        val amount: CashDraft) : LedgerCommand

    data class WithdrawCredit(override val subscription: LedgerId, val credit: LedgerId, val amount: CashDraft,
        val principalReduction: DecimalValue? = null, val confirmExchangeDifference: Boolean = false) : LedgerCommand

    data class ExpireCredit(override val subscription: LedgerId, val credit: LedgerId, val day: Long) : LedgerCommand
}

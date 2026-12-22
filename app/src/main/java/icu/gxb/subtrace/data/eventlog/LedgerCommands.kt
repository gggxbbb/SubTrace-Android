package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.Money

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
}

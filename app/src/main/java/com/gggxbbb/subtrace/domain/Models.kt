package com.gggxbbb.subtrace.domain

import kotlinx.serialization.Serializable
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

@Serializable
enum class TrackingMode { CYCLE, MANUAL }

@Serializable
enum class CycleUnit { DAY, WEEK, MONTH, YEAR, FIXED_DAYS }

@Serializable
enum class SubscriptionStatus { ACTIVE, CANCELLED, ARCHIVED }

@Serializable
enum class PaymentSource { AUTO, MANUAL, PROMO, BUNDLE }

@Serializable
data class Money(val amount: String, val currency: String, val base: String)

@Serializable
data class Rate(val currency: String, val toBase: String)

@Serializable
data class Subscription(
    val id: String,
    val name: String,
    val category: String = "",
    val startDay: Long,
    val mode: TrackingMode = TrackingMode.CYCLE,
    val cycleUnit: CycleUnit = CycleUnit.MONTH,
    val cycleCount: Int = 1,
    val anchorDay: Long = startDay,
    val standardPrice: Money? = null,
    val autoRenew: Boolean = true,
    val status: SubscriptionStatus = SubscriptionStatus.ACTIVE,
    val remindDays: List<Int> = listOf(7, 3, 0),
    val linkedPackage: String? = null,
)

@Serializable
data class Payment(
    val id: String,
    val subscriptionId: String,
    val paidDay: Long,
    val startDay: Long,
    val endDay: Long,
    val amount: Money?,
    val refundedBase: String = "0",
    val source: PaymentSource = PaymentSource.MANUAL,
    val bundleId: String? = null,
    val note: String = "",
    val bundleWeightBase: String? = null,
    val bundleFixedBase: String? = null,
)

@Serializable
data class Bundle(
    val id: String,
    val name: String,
    val total: Money,
    val paidDay: Long,
    val startDay: Long,
    val endDay: Long,
    val archived: Boolean = false,
)

@Serializable
data class LedgerState(
    val subscriptions: Map<String, Subscription> = emptyMap(),
    val payments: Map<String, Payment> = emptyMap(),
    val bundles: Map<String, Bundle> = emptyMap(),
    val rates: Map<String, Rate> = emptyMap(),
)

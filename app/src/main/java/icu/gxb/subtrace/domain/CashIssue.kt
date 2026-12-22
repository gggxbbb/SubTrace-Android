package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
sealed interface CashIssue {
    @Serializable
    @SerialName("pending")
    data class Pending(val reminderDay: Long? = null) : CashIssue

    @Serializable
    @SerialName("unconverted")
    data class Unconverted(val amount: String, val currency: String) : CashIssue {
        init {
            require(currency == originalCurrencyCode(currency)) { "原币代码无效" }
            requireCurrencyPrecision(enteredDecimal(amount, "实付原币"), currency)
        }
    }
}

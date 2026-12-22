package icu.gxb.subtrace.ui

import android.os.Parcel
import android.util.Base64
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.newId
import java.io.ObjectInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class DirectoryFilterRestoreTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun restoresV040UnknownSelectionAsAllAndSavesAll() {
        // 使用 0.4.0 的 SubscriptionFilter.UNKNOWN 经 ObjectOutputStream 写出的枚举值。
        val enumBytes = Base64.decode("rO0ABX5yACZpY3UuZ3hiLnN1YnRyYWNlLnVpLlN1YnNjcmlwdGlvbkZpbHRlcgAAAAAAAAAAEgAAeHIADmphdmEubGFuZy5FbnVtAAAAAAAAAAASAAB4cHQAB1VOS05PV04=", Base64.DEFAULT)
        val legacy = ObjectInputStream(enumBytes.inputStream()).use { it.readObject() as SubscriptionFilter }
        val parcel = Parcel.obtain()
        val restoredState = try {
            parcel.writeValue(mutableStateOf(legacy))
            parcel.setDataPosition(0)
            parcel.readValue(SubscriptionFilter::class.java.classLoader)
        } finally {
            parcel.recycle()
        }
        val sub = Subscription(newId(), "已记录金额的订阅", startDay = 1)
        val payment = Payment(newId(), sub.id, 1, 1, 31, Money("30", "CNY"))
        val ledger = LedgerState(subscriptions = mapOf(sub.id to sub), payments = mapOf(payment.id to payment))
        val compiled = compileUiFixture(ledger)
        val mounted = mutableStateOf(true)
        var registry = SaveableStateRegistry(null) { true }
        compose.setContent {
            if (mounted.value) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                SubscriptionList(compiled, 2) {}
            }
        }
        val state = compose.runOnIdle { registry.performSave().also { mounted.value = false } }
        fun filterValue(value: Any?) = (value as? MutableState<*>)?.value as? SubscriptionFilter
        val filterKey = state.entries.single { (_, values) -> values.any { filterValue(it) != null } }.key
        val restoredValues = state + (filterKey to state.getValue(filterKey).map {
            if (filterValue(it) != null) restoredState else it
        })
        compose.runOnIdle {
            registry = SaveableStateRegistry(restoredValues) { true }
            mounted.value = true
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
        val directory = compose.onNodeWithTag("subscription-directory")
        directory.performScrollToNode(hasText(sub.name))
        compose.runOnIdle {
            assertNull(registry.consumeRestored(filterKey))
            val saved = registry.performSave().getValue(filterKey).mapNotNull(::filterValue)
            assertEquals(listOf(SubscriptionFilter.ALL), saved)
        }
        directory.performScrollToNode(hasContentDescription("筛选与排序"))
        compose.onNodeWithContentDescription("筛选与排序").performClick()
        compose.onNodeWithText("全部").performClick()
        compose.onNodeWithText("今日有效").assertExists()
        compose.onNodeWithText("待补金额").assertDoesNotExist()
    }
}

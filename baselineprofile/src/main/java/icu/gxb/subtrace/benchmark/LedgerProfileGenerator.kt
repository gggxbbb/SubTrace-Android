package icu.gxb.subtrace.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerProfileGenerator {
    @get:Rule val profiles = BaselineProfileRule()

    @Before fun prepare() = prepareLedger()

    @Test fun startup() = profiles.collect(APP, includeInStartupProfile = true, filterPredicate = ::appRule) {
        pressHome()
        openDirectory()
    }

    @Test fun entryAndReport() = profiles.collect(APP, filterPredicate = ::appRule) {
        openDirectory()
        openSubscription()
        openEntry()
        device.pressBack()
        device.pressBack()
        openReport()
    }

    private fun appRule(rule: String) = rule.dropWhile { it in "HSP" }.startsWith("Licu/gxb/subtrace/")
}

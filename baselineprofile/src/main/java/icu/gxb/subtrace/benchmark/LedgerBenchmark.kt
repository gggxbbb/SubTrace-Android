package icu.gxb.subtrace.benchmark

import android.os.Trace
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
@OptIn(ExperimentalMetricApi::class)
class LedgerBenchmark(private val profile: BaselineProfileMode) {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Before fun prepare() = prepareLedger()

    // 两组执行相同的预热，让测量中的编译差异仅来自预置配置。
    private val compilation get() = CompilationMode.Partial(profile, warmupIterations = 1)

    @Test fun startup() = benchmark.measureRepeated(
        packageName = APP,
        metrics = listOf(StartupTimingMetric(), journeyMetric("OpenDirectory")),
        compilationMode = compilation,
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) { traceJourney("OpenDirectory") { openDirectory() } }

    @Test fun entry() = measureScreen("OpenEntry", { openSubscription() }, { openEntry() })

    @Test fun report() = measureScreen("OpenReport", {}, { openReport() })

    private fun measureScreen(name: String, prepareScreen: MacrobenchmarkScope.() -> Unit,
                              open: MacrobenchmarkScope.() -> Unit) = benchmark.measureRepeated(
        packageName = APP,
        metrics = listOf(journeyMetric(name), FrameTimingMetric()),
        compilationMode = compilation,
        iterations = 5,
        setupBlock = {
            killProcess()
            openDirectory()
            prepareScreen()
        },
    ) { traceJourney(name) { open() } }

    private fun journeyMetric(name: String) = TraceSectionMetric(name, TraceSectionMetric.Mode.First, targetPackageOnly = false)

    private inline fun traceJourney(name: String, action: () -> Unit) {
        Trace.beginSection(name)
        try { action() } finally { Trace.endSection() }
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun modes() = listOf(BaselineProfileMode.Disable, BaselineProfileMode.Require)
    }
}

package icu.gxb.subtrace.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class LedgerPageCache {
    val directory = LedgerPageSlot<Pair<CompiledLedger, Long>, DirectoryContent>()
    val report = LedgerPageSlot<ReportRequest, ReportPage>()

    suspend fun warmCurrentMonth(ledger: CompiledLedger, today: Long) {
        if (report.hasRequestedPage) return
        val range = reportRange(ReportPeriod.MONTH, today, today, today).through(today)
        val request = ReportRequest(ledger, ReportPeriod.MONTH, range, today)
        report.refresh(request, request::calculate)
    }
}

internal class LedgerPageSlot<K, V : Any> {
    private var snapshot by mutableStateOf<Pair<K, V>?>(null)
    private var generation = 0L
    val current: V? get() = snapshot?.second
    val hasRequestedPage: Boolean get() = generation != 0L

    suspend fun refresh(key: K, calculate: () -> V) {
        val request = ++generation
        if (snapshot?.first == key) return
        val result = withContext(Dispatchers.Default) { calculate() }
        if (generation == request) snapshot = key to result
    }
}

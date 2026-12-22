package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime

internal suspend fun compileScreenFixture(directory: File, target: LedgerState, day: Long): CompiledLedger {
    val repository = LedgerRepository(directory.resolve("ledger.jsonl"), LedgerId(newId()))
    repository.open()
    val initial = (repository.state.value as RepositoryState.Ready).ledger
    val date = LocalDate.ofEpochDay(day)
    val events = ScreenEventPlanner(initial, date, OffsetDateTime.parse("2026-12-22T12:00:00+08:00")).plan(target)
    val preview = requireNotNull(repository.preview("登记测试账目", date, events))
    repository.commit(preview)
    return (repository.state.value as RepositoryState.Ready).ledger
}

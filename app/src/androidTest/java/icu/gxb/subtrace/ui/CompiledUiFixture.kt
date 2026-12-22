package icu.gxb.subtrace.ui

import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.platform.newId
import java.io.File
import kotlinx.coroutines.runBlocking

internal fun compileUiFixture(state: LedgerState): CompiledLedger = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    LedgerStore.openJournal(File(context.cacheDir, "ui-ledger-tests/${newId()}"), newId()).use { store ->
        store.update("登记界面测试账目") { state }
        store.awaitCompiled()
    }
}

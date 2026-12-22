package icu.gxb.subtrace

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.material3.SnackbarHostState
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.ui.LedgerPageCache
import icu.gxb.subtrace.ui.PendingImport
import icu.gxb.subtrace.ui.LedgerActions
import icu.gxb.subtrace.platform.RenewalReminders
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class LedgerViewModel(application: Application) : AndroidViewModel(application) {
    val store = LedgerStore.open(application)
    val state: StateFlow<LedgerState?> = store.state.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val actions = LedgerActions(store, viewModelScope, SnackbarHostState()) { RenewalReminders.scanSoon(application) }
    internal val pages = LedgerPageCache()
    internal val pendingImport = PendingImport()

    override fun onCleared() {
        pendingImport.manualExport?.let(store::discardBackup)
        pendingImport.preview?.let(store::discardImport)
        store.close()
    }
}

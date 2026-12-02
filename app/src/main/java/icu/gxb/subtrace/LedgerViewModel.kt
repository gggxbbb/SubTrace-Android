package icu.gxb.subtrace

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.ui.LedgerPageCache
import icu.gxb.subtrace.ui.PendingImport
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class LedgerViewModel(application: Application) : AndroidViewModel(application) {
    val store = LedgerStore.open(application)
    val state: StateFlow<LedgerState?> = store.state.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val pages = LedgerPageCache()
    internal val pendingImport = PendingImport()

    override fun onCleared() {
        store.close()
    }
}

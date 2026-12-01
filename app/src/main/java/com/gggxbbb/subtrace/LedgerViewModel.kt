package com.gggxbbb.subtrace

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gggxbbb.subtrace.data.LedgerStore
import com.gggxbbb.subtrace.domain.LedgerState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class LedgerViewModel(application: Application) : AndroidViewModel(application) {
    val store = LedgerStore.open(application)
    val state: StateFlow<LedgerState?> = store.state.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    override fun onCleared() {
        store.close()
    }
}

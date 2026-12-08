package com.lastwave.app.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.data.local.db.SongPlayStatsDao
import com.lastwave.app.data.local.db.SongPlayStatsEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ListeningStatsViewModel @Inject constructor(
    private val songPlayStatsDao: SongPlayStatsDao,
) : ViewModel() {

    private val retryCount = MutableStateFlow(0)

    internal val uiState = retryCount.flatMapLatest {
        songPlayStatsDao.observeAll()
            .map<List<SongPlayStatsEntity>, ListeningStatsUiState> { rows ->
                ListeningStatsUiState.Ready(summarizeRecordedListening(rows))
            }
            .flowOn(Dispatchers.Default)
            .onStart { emit(ListeningStatsUiState.Loading) }
            .catch { emit(ListeningStatsUiState.Failed) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ListeningStatsUiState.Loading)

    fun retry() {
        retryCount.update { it + 1 }
    }
}

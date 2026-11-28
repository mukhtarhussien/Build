package com.genlauncher.moddl.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.genlauncher.moddl.data.download.DownloadEvent
import com.genlauncher.moddl.data.download.DownloadManager
import com.genlauncher.moddl.data.model.CatalogMod
import com.genlauncher.moddl.data.model.GameEdition
import com.genlauncher.moddl.data.model.ModManifest
import com.genlauncher.moddl.data.remote.CatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CatalogUiState(
    val isLoading: Boolean = false,
    val edition: GameEdition = GameEdition.ZERO_HOUR,
    val mods: List<CatalogMod> = emptyList(),
    val query: String = "",
    val error: String? = null,
) {
    val filtered: List<CatalogMod>
        get() = if (query.isBlank()) mods else mods.filter {
            it.displayName.contains(query, ignoreCase = true)
        }
}

sealed class DownloadUiState {
    object Idle : DownloadUiState()
    data class Running(val fileName: String, val bytes: Long, val total: Long?, val filesDone: Int, val filesTotal: Int) : DownloadUiState()
    data class Finished(val folder: String) : DownloadUiState()
    data class Error(val message: String) : DownloadUiState()
}

class CatalogViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = CatalogRepository()
    private val downloadManager = DownloadManager(application)

    private val _state = MutableStateFlow(CatalogUiState())
    val state: StateFlow<CatalogUiState> = _state.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadUiState>(DownloadUiState.Idle)
    val downloadState: StateFlow<DownloadUiState> = _downloadState.asStateFlow()

    init {
        load(GameEdition.ZERO_HOUR)
    }

    fun load(edition: GameEdition) {
        _state.value = _state.value.copy(isLoading = true, edition = edition, error = null)
        viewModelScope.launch {
            try {
                val mods = repository.loadCatalog(edition)
                _state.value = _state.value.copy(isLoading = false, mods = mods)
            } catch (e: Exception) {
                _state.value = _state.value.copy(isLoading = false, error = e.message ?: "Failed to load catalog")
            }
        }
    }

    fun onQueryChange(query: String) {
        _state.value = _state.value.copy(query = query)
    }

    fun startDownload(manifest: ModManifest, modDisplayName: String, destinationTree: Uri) {
        val folderName = buildString {
            append(modDisplayName.filterNot { it == '/' || it == '\\' })
            manifest.version?.let { append('/').append(it.filterNot { c -> c == '/' || c == '\\' }) }
        }
        viewModelScope.launch {
            try {
                downloadManager.download(manifest, destinationTree, folderName).collect { event ->
                    _downloadState.value = when (event) {
                        is DownloadEvent.Progress -> DownloadUiState.Running(
                            event.currentFile, event.bytesRead, event.totalBytes, event.filesDone, event.filesTotal,
                        )
                        is DownloadEvent.ChecksumRetry -> _downloadState.value // keep last progress visible
                        is DownloadEvent.Done -> DownloadUiState.Finished(event.destinationFolderName)
                        is DownloadEvent.Failed -> DownloadUiState.Error(event.message)
                    }
                }
            } catch (e: Exception) {
                _downloadState.value = DownloadUiState.Error(e.message ?: "Download failed")
            }
        }
    }

    fun resetDownloadState() {
        _downloadState.value = DownloadUiState.Idle
    }
}

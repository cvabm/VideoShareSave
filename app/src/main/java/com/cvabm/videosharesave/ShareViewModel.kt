package com.cvabm.videosharesave

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val loading: Boolean = false,
    val status: String = "",
    val error: Boolean = false,
    val videos: List<CachedVideo> = emptyList(),
    val thumbnail: Bitmap? = null,
    val lastSavedUri: Uri? = null
)

class ShareViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state
    private var importJob: Job? = null
    private var saveJob: Job? = null

    fun importShare(intent: Intent?) {
        val uris = ShareImport.extractUris(intent)
        if (uris.isEmpty()) {
            _state.value = UiState(status = "没有收到可保存的影片", error = true)
            return
        }
        importJob?.cancel()
        saveJob?.cancel()
        importJob = viewModelScope.launch {
            _state.value = UiState(loading = true, status = "正在接收分享的影片…")
            val imported = mutableListOf<CachedVideo>()
            try {
                withContext(Dispatchers.IO) {
                    ShareImport.clearCache(getApplication())
                    uris.forEachIndexed { index, uri ->
                        _state.value = UiState(
                            loading = true,
                            status = "正在接收分享的影片 ${index + 1}/${uris.size}…"
                        )
                        imported += ShareImport.cacheVideo(getApplication(), uri)
                    }
                }
                val thumb = withContext(Dispatchers.IO) {
                    firstFrame(imported.first().cacheFile.absolutePath)
                }
                _state.value = UiState(
                    videos = imported,
                    thumbnail = thumb,
                    status = ""
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = UiState(
                    videos = imported,
                    error = true,
                    status = e.message ?: "接收影片失败"
                )
            }
        }
    }

    fun saveAll() {
        val current = _state.value.videos
        if (current.isEmpty()) {
            _state.value = _state.value.copy(status = "没有收到可保存的影片", error = true)
            return
        }
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = false, lastSavedUri = null)
            try {
                var lastUri: Uri? = null
                withContext(Dispatchers.IO) {
                    current.forEachIndexed { index, video ->
                        _state.value = _state.value.copy(
                            loading = true,
                            status = "正在保存 ${index + 1}/${current.size}…"
                        )
                        val uri = GallerySaver.saveVideo(getApplication(), video)
                        video.galleryUri = uri
                        lastUri = uri
                    }
                }
                val count = current.size
                _state.value = _state.value.copy(
                    loading = false,
                    error = false,
                    lastSavedUri = lastUri,
                    status = "已保存 $count 部影片到相册「${GallerySaver.ALBUM_DIR}」"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    loading = false,
                    error = true,
                    status = e.message ?: "保存失败"
                )
            }
        }
    }

    fun permissionDenied() {
        _state.value = _state.value.copy(status = "需要存储权限才能写入相册", error = true)
    }

    fun resetIdle() {
        _state.value = UiState()
    }

    private fun firstFrame(path: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.getFrameAtTime(0)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}

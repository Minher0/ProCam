package com.procam.gallery

import android.app.Application
import android.content.IntentSender
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.procam.ui.Thumbnail
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

class GalleryViewModel(app: Application) : AndroidViewModel(app), GalleryImages {

    private val repo = GalleryRepository(app)

    private val _items = MutableStateFlow<List<GalleryItem>?>(null)
    /** Photos newest first; null while the first query runs. */
    val items: StateFlow<List<GalleryItem>?> = _items.asStateFlow()

    private val _latest = MutableStateFlow<Thumbnail?>(null)
    /** Thumbnail of the newest photo on disk, for the camera's gallery button. */
    val latest: StateFlow<Thumbnail?> = _latest.asStateFlow()

    init {
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            // A capture writes two files and flips IS_PENDING: coalesce the burst of notifications.
            repo.changes().onStart { emit(Unit) }.debounce(150).collect { refresh() }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val list = repo.query()
            _items.value = list
            val first = list.firstOrNull()
            if (first == null) {
                _latest.value = null
            } else if (_latest.value?.id != first.key) {
                repo.thumbnail(first, THUMB_PX)?.let { _latest.value = Thumbnail(it, 0, first.dateTaken, id = first.key) }
            }
        }
    }

    /** Deletes photos (every file of each). [onConsent] receives the system dialog when one is needed. */
    fun delete(items: List<GalleryItem>, onConsent: (IntentSender) -> Unit, onFailed: () -> Unit) {
        viewModelScope.launch {
            when (val r = repo.delete(items)) {
                GalleryRepository.DeleteResult.Deleted -> refresh()
                is GalleryRepository.DeleteResult.NeedsConsent -> onConsent(r.intentSender)
                is GalleryRepository.DeleteResult.Failed -> onFailed()
            }
        }
    }

    override fun cachedThumbnail(item: GalleryItem) = repo.cachedThumbnail(item)
    override suspend fun thumbnail(item: GalleryItem, sizePx: Int) = repo.thumbnail(item, sizePx)
    override suspend fun full(item: GalleryItem, maxPx: Int) = repo.decode(item, maxPx)
    override suspend fun info(item: GalleryItem) = repo.info(item)

    companion object {
        const val THUMB_PX = 320
    }
}

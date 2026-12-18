package com.procam.gallery

import android.graphics.Bitmap
import androidx.compose.runtime.staticCompositionLocalOf

/** Where the gallery UI gets its pixels and metadata. Faked in screenshot tests. */
interface GalleryImages {
    /** A thumbnail already in memory, to show without a fade (never flash what is cached). */
    fun cachedThumbnail(item: GalleryItem): Bitmap?
    suspend fun thumbnail(item: GalleryItem, sizePx: Int): Bitmap?
    suspend fun full(item: GalleryItem, maxPx: Int): Bitmap?
    suspend fun info(item: GalleryItem): PhotoInfo?
}

val LocalGalleryImages = staticCompositionLocalOf<GalleryImages> { error("No GalleryImages provided") }

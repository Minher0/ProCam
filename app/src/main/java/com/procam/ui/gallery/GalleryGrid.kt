package com.procam.ui.gallery

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.gallery.GalleryItem
import com.procam.gallery.LocalGalleryImages
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass
import com.procam.ui.theme.glassPress
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay

/**
 * A photo's thumbnail. Shown at once when it is already in memory, faded in over 220 ms when it
 * comes from disk (motionist: never fade what is cached, never flash).
 */
@Composable
fun PhotoThumbnail(item: GalleryItem, modifier: Modifier = Modifier, sizePx: Int = 320) {
    val images = LocalGalleryImages.current
    val motion = LocalMotion.current
    val cached = remember(item.key) { images.cachedThumbnail(item)?.asImageBitmap() }
    var bitmap by remember(item.key) { mutableStateOf<ImageBitmap?>(cached) }
    val alpha = remember(item.key) { Animatable(if (cached != null) 1f else 0f) }
    LaunchedEffect(item.key) {
        if (bitmap != null) return@LaunchedEffect
        images.thumbnail(item, sizePx)?.let {
            bitmap = it.asImageBitmap()
            if (motion.enabled) alpha.animateTo(1f, tween(220)) else alpha.snapTo(1f)
        }
    }
    Box(modifier.background(ProColors.SheetCell)) {
        bitmap?.let {
            Image(
                it, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value },
            )
        }
    }
}

/**
 * Small "RAW" tag on photos that have a DNG: black on amber, as in the top bar, so it reads over
 * any thumbnail (amber words on a thin veil fall to 2:1 over a bright one).
 */
@Composable
fun RawBadge(modifier: Modifier = Modifier) {
    Text(
        "RAW",
        style = ProType.Caption.copy(fontWeight = FontWeight.Bold),
        color = GlassTokens.ActiveGlyph,
        modifier = modifier
            .background(GlassTokens.ActiveFill, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** "12 photos · 2 videos", or just one of them. */
@Composable
private fun galleryCount(items: List<GalleryItem>): String {
    val videos = items.count { it.isVideo }
    val photos = items.size - videos
    val parts = listOfNotNull(
        if (photos > 0 || videos == 0) pluralStringResource(R.plurals.gallery_count, photos, photos) else null,
        if (videos > 0) pluralStringResource(R.plurals.gallery_video_count, videos, videos) else null,
    )
    return parts.joinToString(" \u00B7 ")
}

/** Video length, bottom right of a video's thumbnail: "▶ 01:23". */
@Composable
fun DurationBadge(durationMs: Long, modifier: Modifier = Modifier) {
    Text(
        "\u25B6 " + com.procam.camera.Format.duration(durationMs / 1000),
        style = ProType.Caption,
        color = ProColors.Label,
        modifier = modifier
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** All ProCam photos, newest first, three or more per row depending on width. */
@Composable
fun GalleryGrid(
    items: List<GalleryItem>?,
    onBack: () -> Unit,
    onOpen: (GalleryItem, TransformOrigin) -> Unit,
    showAccessFooter: Boolean,
    onRequestAccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var rootSize by remember { mutableStateOf(IntSize(1, 1)) }
    Column(
        modifier
            .fillMaxSize()
            .background(ProColors.Black)
            .onSizeChanged { rootSize = it },
    ) {
        Row(Modifier.statusBarsPadding().height(60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .size(44.dp)
                    .glassPress(interaction, CircleShape)
                    .glass(CircleShape, LocalGlass.current)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back_to_camera), tint = ProColors.Label, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.padding(start = 16.dp, bottom = 12.dp)) {
            Text(stringResource(R.string.gallery_title), style = ProType.Title, color = ProColors.Label)
            if (!items.isNullOrEmpty()) {
                Text(
                    galleryCount(items),
                    style = ProType.Subhead,
                    color = ProColors.Label2,
                )
            }
        }

        when {
            items == null -> Unit
            items.isEmpty() -> EmptyGallery(onBack, showAccessFooter, onRequestAccess)
            else -> {
                val state = rememberLazyGridState()
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(110.dp),
                    state = state,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items.size, key = { items[it].key }) { index ->
                        val item = items[index]
                        GridCell(item, index, rootSize) { origin -> onOpen(item, origin) }
                    }
                    if (showAccessFooter) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            AccessFooter(onRequestAccess)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GridCell(item: GalleryItem, index: Int, rootSize: IntSize, onClick: (TransformOrigin) -> Unit) {
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.96f else 1f, motion.fastSpatial(), label = "cellPress")
    var bounds by remember { mutableStateOf(Rect.Zero) }
    // Entrance: the first nine photos rise in with a 70 ms stagger (slowSpatial).
    val entrance = remember { Animatable(if (motion.enabled && index < 9) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (entrance.value < 1f) {
            delay(index * 70L)
            entrance.animateTo(1f, motion.slowSpatial())
        }
    }
    val description = stringResource(R.string.cd_photo, formatDate(item.dateTaken))
    Box(
        Modifier
            .aspectRatio(1f)
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .graphicsLayer {
                val p = entrance.value
                alpha = p.coerceIn(0f, 1f)
                translationY = (1f - p) * with(density) { 24.dp.toPx() }
                val s = (0.96f + 0.04f * p) * pressScale
                scaleX = s
                scaleY = s
            }
            .clickable(interactionSource = interaction, indication = null, role = Role.Image) {
                val c = bounds.center
                onClick(TransformOrigin(c.x / rootSize.width, c.y / rootSize.height))
            }
            .semantics { contentDescription = description },
    ) {
        PhotoThumbnail(item, Modifier.fillMaxSize())
        if (item.raw != null) RawBadge(Modifier.align(Alignment.BottomStart).padding(4.dp))
        if (item.isVideo) DurationBadge(item.durationMs, Modifier.align(Alignment.BottomEnd).padding(4.dp))
    }
}

@Composable
private fun EmptyGallery(onBack: () -> Unit, showAccessFooter: Boolean, onRequestAccess: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = ProColors.Label2, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.gallery_empty_title), style = ProType.Headline, color = ProColors.Label, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.gallery_empty_body), style = ProType.Subhead, color = ProColors.Label2, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(ProShapes.Pill)
                    .background(ProColors.Safelight)
                    .clickable(role = Role.Button, onClick = onBack)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.gallery_take_photo), style = ProType.Headline, color = ProColors.Black)
            }
            if (showAccessFooter) AccessFooter(onRequestAccess)
        }
    }
}

/** Offered, never forced: older photos (from a previous install) need the photo permission. */
@Composable
private fun AccessFooter(onRequestAccess: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.gallery_access_body),
            style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
            color = ProColors.Label2,
            textAlign = TextAlign.Center,
        )
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .clip(ProShapes.Pill)
                .clickable(role = Role.Button, onClick = onRequestAccess)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.gallery_access_allow), style = ProType.Footnote, color = ProColors.Safelight)
        }
    }
}

internal fun formatDate(millis: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(millis))

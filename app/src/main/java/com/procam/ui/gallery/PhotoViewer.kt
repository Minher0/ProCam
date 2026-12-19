package com.procam.ui.gallery

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.camera.Format
import com.procam.gallery.GalleryItem
import com.procam.gallery.LocalGalleryImages
import com.procam.gallery.PhotoInfo
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.GlassVariant
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass
import com.procam.ui.theme.glassPress
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BurstMode
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.selected
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Full-screen photo viewer: swipe between photos, pinch or double-tap to zoom, drag down to close.
 * Tapping the photo hides or shows the bars.
 */
@Composable
fun PhotoViewer(
    items: List<GalleryItem>,
    startKey: Long,
    onClose: () -> Unit,
    onShowGrid: () -> Unit,
    onShare: (GalleryItem) -> Unit,
    onOpenWith: (GalleryItem) -> Unit,
    onDelete: (GalleryItem) -> Unit,
    modifier: Modifier = Modifier,
    initialInfo: Boolean = false,
    /** How many photos [GalleryItem] stands for: a burst's cover stands for the whole burst. */
    burstSize: (GalleryItem) -> Int = { 1 },
    onOpenBurst: (GalleryItem) -> Unit = {},
) {
    if (items.isEmpty()) return
    val motion = LocalMotion.current
    val startIndex = remember { items.indexOfFirst { it.key == startKey }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = startIndex) { items.size }
    var chrome by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var dismissProgress by remember { mutableFloatStateOf(0f) }
    var showInfo by remember { mutableStateOf(initialInfo) }
    var confirmDelete by remember { mutableStateOf<GalleryItem?>(null) }
    val current = items.getOrNull(pager.currentPage) ?: items.last()

    Box(
        modifier
            .fillMaxSize()
            // The background thins out as the photo is dragged down, revealing what is beneath.
            .drawBehind { drawRect(Color.Black.copy(alpha = 1f - dismissProgress)) },
    ) {
        HorizontalPager(
            state = pager,
            key = { items[it].key },
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            userScrollEnabled = !zoomed,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val isCurrent = page == pager.currentPage
            val item = items[page]
            if (item.isVideo) {
                VideoPage(
                    item = item,
                    active = isCurrent,
                    onTap = { chrome = !chrome },
                    onZoomChange = { if (isCurrent) zoomed = it },
                    onDismissProgress = { if (isCurrent) dismissProgress = it },
                    onDismiss = onClose,
                )
            } else {
                ZoomablePhoto(
                    item = item,
                    active = isCurrent,
                    onTap = { chrome = !chrome },
                    onZoomChange = { if (isCurrent) zoomed = it },
                    onDismissProgress = { if (isCurrent) dismissProgress = it },
                    onDismiss = onClose,
                )
            }
        }

        val barsVisible = chrome && dismissProgress == 0f
        AnimatedVisibility(
            barsVisible,
            enter = motion.fadeInEffect(),
            exit = motion.fadeOutEffect(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ViewerTopBar(current, onClose, onShowGrid)
                // A burst shows as its first frame: this opens all of them.
                val size = burstSize(current)
                AnimatedVisibility(size > 1, enter = motion.fadeInEffect(), exit = motion.fadeOutEffect()) {
                    var last by remember { mutableIntStateOf(size) }
                    if (size > 1) last = size
                    BurstChip(last) { onOpenBurst(current) }
                }
            }
        }
        AnimatedVisibility(
            barsVisible,
            enter = motion.fadeInEffect(),
            exit = motion.fadeOutEffect(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 24.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AnimatedVisibility(showInfo, enter = motion.expandIn(), exit = motion.collapseOut()) {
                    InfoCard(current, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
                // One glass capsule for the actions, floating over the photo: no band across it.
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    ViewerAction(Icons.Outlined.Share, stringResource(R.string.action_share)) { onShare(current) }
                    ViewerAction(Icons.Outlined.Info, stringResource(R.string.action_info), active = showInfo) { showInfo = !showInfo }
                    ViewerAction(Icons.Outlined.OpenInNew, stringResource(R.string.action_open_with)) { onOpenWith(current) }
                    ViewerAction(Icons.Outlined.Delete, stringResource(R.string.action_delete)) {
                        confirmDelete = current
                    }
                }
            }
        }
    }

    confirmDelete?.let { item ->
        val size = burstSize(item)
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = ProColors.Sheet,
            title = {
                Text(
                    stringResource(if (size > 1) R.string.delete_title_burst else R.string.delete_title),
                    style = ProType.Headline, color = ProColors.Label,
                )
            },
            text = {
                Text(
                    if (size > 1) {
                        pluralStringResource(R.plurals.delete_body_burst, size, size)
                    } else {
                        stringResource(
                            when {
                                item.isVideo -> R.string.delete_body_video
                                item.jpeg != null && item.raw != null -> R.string.delete_body_both
                                else -> R.string.delete_body_one
                            },
                        )
                    },
                    style = ProType.Subhead, color = ProColors.Label2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    onDelete(item)
                }) { Text(stringResource(R.string.action_delete), color = ProColors.Signal, style = ProType.Headline) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(stringResource(R.string.action_cancel), color = ProColors.Label, style = ProType.Headline)
                }
            },
        )
    }
}

@Composable
private fun ViewerTopBar(item: GalleryItem, onClose: () -> Unit, onShowGrid: () -> Unit) {
    // Glass over the photo, as on the camera screen: two round buttons and the date in a capsule.
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(64.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundIcon(Icons.Rounded.Close, stringResource(R.string.cd_close), onClose)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(formatDate(item.dateTaken), style = ProType.Footnote, color = ProColors.Label, textAlign = TextAlign.Center)
                Text(
                    when {
                        item.isVideo -> stringResource(R.string.label_video)
                        item.jpeg != null && item.raw != null -> "RAW + JPEG"
                        item.raw != null -> "RAW"
                        else -> "JPEG"
                    },
                    style = ProType.Caption,
                    color = ProColors.Label,
                )
            }
        }
        RoundIcon(Icons.Outlined.GridView, stringResource(R.string.cd_all_photos), onShowGrid)
    }
}

/** "Burst · 24 photos ›" on glass, under the date: opens the burst's own grid. */
@Composable
private fun BurstChip(count: Int, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val description = stringResource(R.string.cd_open_burst)
    Row(
        Modifier
            .padding(top = 4.dp)
            .heightIn(min = 44.dp)
            .glassPress(interaction, ProShapes.Pill)
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.BurstMode, contentDescription = null, tint = ProColors.Label, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(pluralStringResource(R.plurals.burst_photos, count, count), style = ProType.Footnote, color = ProColors.Label)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = ProColors.Label2, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(44.dp)
            .glassPress(interaction, CircleShape)
            .glass(CircleShape, LocalGlass.current)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = ProColors.Label, modifier = Modifier.size(22.dp))
    }
}

/** An action of the viewer's glass toolbar. Active (the info panel open): amber disc, black glyph. */
@Composable
private fun ViewerAction(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (active) GlassTokens.ActiveFill else GlassTokens.ActiveFill.copy(alpha = 0f), motion.defaultEffects(), label = "actionFill")
    val glyph by animateColorAsState(if (active) GlassTokens.ActiveGlyph else ProColors.Label, motion.defaultEffects(), label = "actionGlyph")
    Column(
        Modifier
            .heightIn(min = 56.dp)
            .widthIn(min = 64.dp)
            // Rounded, not a capsule: a capsule's ends would cut into a long label ("Ouvrir avec").
            .glassPress(interaction, ProShapes.Thumbnail)
            .clip(ProShapes.Thumbnail)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { selected = active }
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(width = 40.dp, height = 28.dp).background(fill, ProShapes.Pill), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = glyph, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(label, style = ProType.Caption, color = ProColors.Label, maxLines = 1, softWrap = false)
    }
}

/** Shooting data, read from the file's EXIF when the panel opens. */
@Composable
private fun InfoCard(item: GalleryItem, modifier: Modifier = Modifier) {
    val images = LocalGalleryImages.current
    val context = LocalContext.current
    val info by produceState<PhotoInfo?>(null, item.key) { value = images.info(item) }
    Column(
        modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .glass(ProShapes.Card, LocalGlass.current, GlassVariant.Regular)
            .padding(16.dp),
    ) {
        Text(formatDate(item.dateTaken), style = ProType.Headline, color = ProColors.Label)
        val i = info
        if (i != null) {
            val exposure = listOfNotNull(
                i.iso?.let { "ISO $it" },
                i.exposureSeconds?.let { Format.shutter((it * 1e9).toLong()) },
                i.aperture?.let { "\u0192/%.1f".format(it) },
                // The 35 mm equivalent is the number photographers reason with; fall back to the real one.
                (i.focalLength35 ?: i.focalLength?.let { f -> (f * 10).toInt() / 10.0 })?.let { "$it mm" },
            )
            if (exposure.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(exposure.joinToString("   "), style = ProType.Value, color = ProColors.Safelight)
            }
            if (item.isVideo) {
                val line = listOfNotNull(
                    if (i.width != null && i.height != null) "${i.width} \u00D7 ${i.height}" else null,
                    i.frameRate?.let { stringResource(R.string.video_fps_value, it) },
                    i.durationMs?.let { Format.duration(it / 1000) },
                )
                if (line.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(line.joinToString("   "), style = ProType.Value, color = ProColors.Safelight)
                }
            } else if (i.width != null && i.height != null) {
                Spacer(Modifier.height(6.dp))
                val mp = i.width.toLong() * i.height / 1_000_000.0
                Text("${i.width} \u00D7 ${i.height} \u00B7 ${"%.1f".format(mp)} MP", style = ProType.Subhead, color = ProColors.Label2)
            }
            i.model?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, style = ProType.Subhead, color = ProColors.Label2)
            }
        }
        val files = listOfNotNull(
            item.jpeg?.let { "JPEG \u00B7 ${Formatter.formatShortFileSize(context, item.jpegBytes)}" },
            item.raw?.let { "DNG \u00B7 ${Formatter.formatShortFileSize(context, item.rawBytes)}" },
            item.video?.let { "MP4 \u00B7 ${Formatter.formatShortFileSize(context, item.videoBytes)}" },
        )
        Spacer(Modifier.height(6.dp))
        Text(files.joinToString("    "), style = ProType.Subhead.copy(fontWeight = FontWeight.Medium), color = ProColors.Label2)
    }
}

/**
 * One photo with pinch/double-tap zoom and drag-down-to-close. Shows the thumbnail at once and
 * crossfades to the full decode when it is ready (never a blank frame).
 */
@Composable
internal fun ZoomablePhoto(
    item: GalleryItem,
    active: Boolean,
    onTap: () -> Unit,
    onZoomChange: (Boolean) -> Unit,
    onDismissProgress: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val images = LocalGalleryImages.current
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val cached = remember(item.key) { images.cachedThumbnail(item)?.asImageBitmap() }
    var thumb by remember(item.key) { mutableStateOf<ImageBitmap?>(cached) }
    var full by remember(item.key) { mutableStateOf<ImageBitmap?>(null) }
    val fullAlpha = remember(item.key) { Animatable(0f) }
    LaunchedEffect(item.key) {
        if (thumb == null) thumb = images.thumbnail(item, 320)?.asImageBitmap()
        images.full(item, 2560)?.let {
            full = it.asImageBitmap()
            fullAlpha.animateTo(1f, motion.defaultEffects())
        }
    }

    val scale = remember { Animatable(1f) }
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val dismissY = remember { Animatable(0f) }
    var size by remember { mutableStateOf(IntSize(1, 1)) }
    val dismissDistance = with(density) { 360.dp.toPx() }
    val commitDistance = with(density) { 120.dp.toPx() }
    val zoomCallback by rememberUpdatedState(onZoomChange)
    val progressCallback by rememberUpdatedState(onDismissProgress)
    val dismissCallback by rememberUpdatedState(onDismiss)
    val tapCallback by rememberUpdatedState(onTap)

    LaunchedEffect(active) {
        if (!active) {
            scale.snapTo(1f)
            offset.snapTo(Offset.Zero)
            dismissY.snapTo(0f)
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { scale.value > 1.01f }.distinctUntilChanged().collect { zoomCallback(it) }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { dismissY.value }.collect { progressCallback((it / dismissDistance).coerceIn(0f, 1f)) }
    }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = (s - 1f).coerceAtLeast(0f) * size.width / 2f
        val maxY = (s - 1f).coerceAtLeast(0f) * size.height / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(item.key) {
                detectTapGestures(
                    onTap = { tapCallback() },
                    onDoubleTap = { p ->
                        // Zoom in on the point that was tapped; a second double-tap fits again.
                        val target = if (scale.value > 1.05f) 1f else 2.5f
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val targetOffset = if (target == 1f) Offset.Zero else clamp((p - c) * (1f - target), target)
                        scope.launch {
                            coroutineScope {
                                launch { scale.animateTo(target, motion.defaultSpatial()) }
                                launch { offset.animateTo(targetOffset, motion.defaultSpatial()) }
                            }
                        }
                    },
                )
            }
            .pointerInput(item.key) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPointerInputChange(down)
                    // 0 undecided, 1 zoom/pan, 2 drag to close, 3 leave it to the pager
                    var mode = 0
                    var total = Offset.Zero
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.firstOrNull { it.id == down.id }?.let { tracker.addPointerInputChange(it) }
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (mode == 3) continue
                        if (pressed >= 2) {
                            mode = 1
                            val old = scale.value
                            val new = (old * event.calculateZoom()).coerceIn(0.8f, 5f)
                            val rel = event.calculateCentroid() - Offset(size.width / 2f, size.height / 2f)
                            // Keep the point between the fingers still while scaling.
                            val next = (offset.value - rel) * (new / old) + rel + event.calculatePan()
                            scope.launch {
                                scale.snapTo(new)
                                offset.snapTo(next)
                            }
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        val pan = event.calculatePan()
                        if (mode == 1 || scale.value > 1.01f) {
                            mode = 1
                            val next = clamp(offset.value + pan, scale.value)
                            scope.launch { offset.snapTo(next) }
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        total += pan
                        if (mode == 0 && total.getDistance() > viewConfiguration.touchSlop) {
                            mode = if (total.y > 0 && abs(total.y) > abs(total.x) * 1.2f) 2 else 3
                        }
                        if (mode == 2) {
                            // 1:1 under the finger, no easing.
                            val next = (dismissY.value + pan.y).coerceAtLeast(0f)
                            scope.launch { dismissY.snapTo(next) }
                            event.changes.forEach { it.consume() }
                        }
                    }
                    when (mode) {
                        1 -> scope.launch {
                            if (scale.value < 1f) {
                                coroutineScope {
                                    launch { scale.animateTo(1f, motion.defaultSpatial()) }
                                    launch { offset.animateTo(Offset.Zero, motion.defaultSpatial()) }
                                }
                            } else {
                                offset.animateTo(clamp(offset.value, scale.value), motion.defaultSpatial())
                            }
                        }
                        2 -> {
                            // Velocity first, then distance.
                            val vy = tracker.calculateVelocity().y
                            if (vy > 1000f || (vy > -300f && dismissY.value > commitDistance)) {
                                dismissCallback()
                            } else {
                                scope.launch { dismissY.animateTo(0f, motion.defaultSpatial(), initialVelocity = vy) }
                            }
                        }
                    }
                }
            }
            .graphicsLayer {
                val p = (dismissY.value / dismissDistance).coerceIn(0f, 1f)
                val s = scale.value * (1f - 0.25f * p)
                scaleX = s
                scaleY = s
                translationX = offset.value.x
                translationY = offset.value.y + dismissY.value
            },
    ) {
        thumb?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        full?.let {
            Image(
                it, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fullAlpha.value },
            )
        }
    }
}

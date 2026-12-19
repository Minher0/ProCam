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
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.BurstMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import com.procam.gallery.GalleryEntry
import com.procam.ui.theme.GlassVariant
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.rememberHeldPress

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
 * Small "RAW" tag on photos that have a DNG: black on the accent, as in the top bar, so it reads over
 * any thumbnail (accent words on a thin veil fall below 3:1 over a bright one).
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

/**
 * All ProCam photos, newest first, three or more per row depending on width; each burst is one
 * cell. Inside a [burst], its frames in shooting order.
 *
 * Selection: "Select", or a long press on a photo, then a tap per photo; a burst cell selects
 * every frame. The selected photos can be shared or deleted together.
 */
@Composable
fun GalleryGrid(
    entries: List<GalleryEntry>?,
    onBack: () -> Unit,
    onOpen: (GalleryEntry, TransformOrigin) -> Unit,
    onShare: (List<GalleryItem>) -> Unit,
    onDelete: (List<GalleryItem>) -> Unit,
    showAccessFooter: Boolean,
    onRequestAccess: () -> Unit,
    modifier: Modifier = Modifier,
    burst: GalleryEntry? = null,
    initialSelection: Set<Long>? = null,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    var rootSize by remember { mutableStateOf(IntSize(1, 1)) }
    // Null: not selecting. Keys of the selected cells otherwise.
    var selection by remember { mutableStateOf(initialSelection) }
    var confirmDelete by remember { mutableStateOf<List<GalleryItem>?>(null) }
    val list = entries.orEmpty()
    // Deleted photos leave the selection.
    LaunchedEffect(entries) {
        selection = selection?.let { sel -> sel.filterTo(HashSet()) { k -> list.any { it.key == k } } }
    }
    val selecting = selection != null
    val selected = selection.orEmpty()
    val chosen = list.filter { it.key in selected }.flatMap { it.items }
    BackHandler(enabled = selecting) { selection = null }

    fun toggle(entry: GalleryEntry) {
        haptics.perform(Haptic.SEGMENT_TICK)
        val sel = selection ?: emptySet()
        selection = if (entry.key in sel) sel - entry.key else sel + entry.key
    }

    Box(
        modifier
            .fillMaxSize()
            .background(ProColors.Black)
            .onSizeChanged { rootSize = it },
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.statusBarsPadding().height(60.dp).fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selecting) {
                    GlassRound(Icons.Rounded.Close, stringResource(R.string.action_cancel)) { selection = null }
                } else {
                    GlassRound(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        stringResource(if (burst != null) R.string.cd_back_to_photos else R.string.cd_back_to_camera),
                        onBack,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (list.isNotEmpty()) {
                    val all = selecting && selected.size == list.size
                    GlassTextButton(
                        stringResource(
                            when {
                                !selecting -> R.string.action_select
                                all -> R.string.action_deselect_all
                                else -> R.string.action_select_all
                            },
                        ),
                    ) {
                        selection = when {
                            !selecting -> emptySet()
                            all -> emptySet()
                            else -> list.mapTo(HashSet()) { it.key }
                        }
                    }
                }
            }
            Column(Modifier.padding(start = 16.dp, bottom = 12.dp)) {
                // The title changes in place: no jump, the count of the selection replaces the title.
                Text(
                    when {
                        selecting -> pluralStringResource(R.plurals.gallery_selected, chosen.size, chosen.size)
                        burst != null -> stringResource(R.string.burst_title)
                        else -> stringResource(R.string.gallery_title)
                    },
                    style = ProType.Title,
                    color = ProColors.Label,
                )
                if (list.isNotEmpty()) {
                    Text(
                        if (burst != null) {
                            pluralStringResource(R.plurals.gallery_count, burst.items.size, burst.items.size) + " \u00B7 " + formatDate(burst.cover.dateTaken)
                        } else {
                            galleryCount(list.flatMap { it.items })
                        },
                        style = ProType.Subhead,
                        color = ProColors.Label2,
                    )
                }
            }

            when {
                entries == null -> Unit
                entries.isEmpty() -> EmptyGallery(onBack, showAccessFooter, onRequestAccess)
                else -> {
                    val state = rememberLazyGridState()
                    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(110.dp),
                        state = state,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        // Room for the selection's toolbar, so the last row is never under it.
                        contentPadding = PaddingValues(bottom = bottom + if (selecting) 96.dp else 16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(list.size, key = { list[it].key }) { index ->
                            val entry = list[index]
                            GridCell(
                                entry = entry,
                                index = index,
                                rootSize = rootSize,
                                selecting = selecting,
                                selected = entry.key in selected,
                                onClick = { origin -> if (selecting) toggle(entry) else onOpen(entry, origin) },
                                onLongClick = {
                                    if (!selecting) {
                                        haptics.perform(Haptic.LONG_PRESS)
                                        selection = setOf(entry.key)
                                    } else {
                                        toggle(entry)
                                    }
                                },
                            )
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

        // The selection's actions, on one glass capsule floating over the grid.
        AnimatedVisibility(
            selecting,
            enter = motion.fadeInEffect() + slideInVertically(motion.defaultSpatial()) { it / 2 },
            exit = motion.fadeOutEffect() + slideOutVertically(motion.fastSpatial()) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
                    .glass(ProShapes.Pill, LocalGlass.current, GlassVariant.Regular)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectionAction(Icons.Outlined.Share, stringResource(R.string.action_share), enabled = chosen.isNotEmpty()) {
                    onShare(chosen)
                }
                SelectionAction(Icons.Outlined.Delete, stringResource(R.string.action_delete), enabled = chosen.isNotEmpty()) {
                    confirmDelete = chosen
                }
            }
        }
    }

    confirmDelete?.let { items ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = ProColors.Sheet,
            title = { Text(stringResource(R.string.delete_title_many), style = ProType.Headline, color = ProColors.Label) },
            text = {
                Text(
                    pluralStringResource(R.plurals.delete_body_many, items.size, items.size),
                    style = ProType.Subhead, color = ProColors.Label2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    selection = null
                    onDelete(items)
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

/** A round glass button of the gallery's header. */
@Composable
private fun GlassRound(icon: ImageVector, description: String, onClick: () -> Unit) {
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

/** A word on a glass capsule ("Select", "Select all"). */
@Composable
private fun GlassTextButton(text: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val motion = LocalMotion.current
    val motionFade = motion.fadeInEffect() togetherWith motion.fadeOutEffect()
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .glassPress(interaction, ProShapes.Pill)
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = text,
            transitionSpec = { motionFade },
            label = "selectLabel",
        ) { t -> Text(t, style = ProType.Footnote.copy(fontWeight = FontWeight.SemiBold), color = ProColors.Label) }
    }
}

@Composable
private fun SelectionAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .heightIn(min = 56.dp)
            .widthIn(min = 88.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .glassPress(interaction, ProShapes.Thumbnail, enabled = enabled)
            .clip(ProShapes.Thumbnail)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = ProColors.Label, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, style = ProType.Caption, color = ProColors.Label, maxLines = 1)
    }
}

@Composable
private fun GridCell(
    entry: GalleryEntry,
    index: Int,
    rootSize: IntSize,
    selecting: Boolean,
    selected: Boolean,
    onClick: (TransformOrigin) -> Unit,
    onLongClick: () -> Unit,
) {
    val item = entry.cover
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = rememberHeldPress(interaction)
    val pressScale by animateFloatAsState(if (pressed) 0.96f else 1f, motion.fastSpatial(), label = "cellPress")
    // Selected: the photo steps back inside its cell (fastSpatial), as a mark that it is held.
    val inset by animateFloatAsState(if (selected) 0.88f else 1f, motion.fastSpatial(), label = "cellSelected")
    var bounds by remember { mutableStateOf(Rect.Zero) }
    // Entrance: the first nine photos rise in with a 70 ms stagger (slowSpatial).
    val entrance = remember { Animatable(if (motion.enabled && index < 9) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (entrance.value < 1f) {
            delay(index * 70L)
            entrance.animateTo(1f, motion.slowSpatial())
        }
    }
    val description = if (entry.isBurst) {
        pluralStringResource(R.plurals.cd_burst_cell, entry.items.size, entry.items.size, formatDate(item.dateTaken))
    } else {
        stringResource(R.string.cd_photo, formatDate(item.dateTaken))
    }
    val selectedText = stringResource(R.string.state_selected)
    val notSelectedText = stringResource(R.string.state_not_selected)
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
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Image,
                onLongClick = onLongClick,
            ) {
                val c = bounds.center
                onClick(TransformOrigin(c.x / rootSize.width, c.y / rootSize.height))
            }
            .semantics {
                contentDescription = description
                if (selecting) {
                    this.selected = selected
                    stateDescription = if (selected) selectedText else notSelectedText
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = inset
                    scaleY = inset
                    // Rounded once it steps back, square in the grid.
                    shape = RoundedCornerShape(((1f - inset) / 0.12f * 10f).coerceIn(0f, 10f).dp)
                    clip = true
                },
        ) {
            PhotoThumbnail(item, Modifier.fillMaxSize())
            if (item.raw != null) RawBadge(Modifier.align(Alignment.BottomStart).padding(4.dp))
            if (item.isVideo) DurationBadge(item.durationMs, Modifier.align(Alignment.BottomEnd).padding(4.dp))
            if (entry.isBurst) BurstCellBadge(entry.items.size, Modifier.align(Alignment.TopStart).padding(4.dp))
        }
        if (selecting) SelectionMark(selected, Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}

/** A burst's cell: the frame count on glass, with the burst glyph. */
@Composable
private fun BurstCellBadge(count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.BurstMode, contentDescription = null, tint = ProColors.Label, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(count.toString(), style = ProType.Caption, color = ProColors.Label)
    }
}

/** The check of a cell while selecting: an empty ring, or the accent disc with a black check. */
@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val fill by animateColorAsState(if (selected) GlassTokens.ActiveFill else Color(0x33000000), motion.defaultEffects(), label = "markFill")
    Box(
        modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.5.dp, if (selected) Color.Transparent else ProColors.Label, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(selected, enter = motion.iconIn(), exit = motion.iconOut()) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = GlassTokens.ActiveGlyph, modifier = Modifier.size(16.dp))
        }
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
                    .background(ProColors.Accent)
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
            Text(stringResource(R.string.gallery_access_allow), style = ProType.Footnote, color = ProColors.Accent)
        }
    }
}

internal fun formatDate(millis: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(millis))

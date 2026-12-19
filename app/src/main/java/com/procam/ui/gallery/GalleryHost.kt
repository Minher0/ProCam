package com.procam.ui.gallery

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.procam.R
import com.procam.gallery.GalleryItem
import com.procam.gallery.GalleryEntry
import androidx.compose.runtime.key
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.Motion

/**
 * Where the gallery is: closed, the grid, the viewer on one photo, or the viewer over the grid;
 * inside a [burst] (its own grid and viewer, over its frames) or across the whole gallery.
 */
@Immutable
data class GalleryRoute(
    val grid: Boolean = false,
    val viewerKey: Long? = null,
    /** Where the viewer grows from (the camera thumbnail or the tapped grid cell). */
    val originX: Float = 0.5f,
    val originY: Float = 0.5f,
    val burst: String? = null,
) {
    val open: Boolean get() = grid || viewerKey != null
    val origin: TransformOrigin get() = TransformOrigin(originX, originY)

    companion object {
        val Saver = Saver<GalleryRoute, List<Any>>(
            save = { listOf(it.grid, it.viewerKey ?: -1L, it.originX, it.originY, it.burst ?: "") },
            restore = {
                GalleryRoute(
                    it[0] as Boolean, (it[1] as Long).takeIf { k -> k >= 0 }, it[2] as Float, it[3] as Float,
                    (it.getOrNull(4) as String?)?.takeIf { b -> b.isNotEmpty() },
                )
            },
        )
    }
}

private fun Motion.pageIn(): EnterTransition = if (!enabled) EnterTransition.None else
    fadeIn(fastEffects()) + scaleIn(fastSpatial(), initialScale = 0.96f)

private fun Motion.pageOut(): ExitTransition = if (!enabled) ExitTransition.None else
    fadeOut(fastEffects()) + scaleOut(fastSpatial(), targetScale = 0.96f)

/** Expressive open: from 0.8 at the tap origin, on defaultSpatial (motionist "detail from a card"). */
private fun Motion.detailIn(origin: TransformOrigin): EnterTransition = if (!enabled) EnterTransition.None else
    fadeIn(fastEffects()) + scaleIn(defaultSpatial(), initialScale = 0.8f, transformOrigin = origin)

private fun Motion.detailOut(origin: TransformOrigin): ExitTransition = if (!enabled) ExitTransition.None else
    fadeOut(fastEffects()) + scaleOut(defaultSpatial(), targetScale = 0.8f, transformOrigin = origin)

/**
 * The gallery layers over the camera. Everything Android-specific (share sheet, delete consent,
 * photo permission) is handled here so the grid and the viewer stay pure UI.
 */
@Composable
fun GalleryHost(
    items: List<GalleryItem>?,
    route: GalleryRoute,
    onRoute: (GalleryRoute) -> Unit,
    onDelete: (List<GalleryItem>, onConsent: (android.content.IntentSender) -> Unit) -> Unit,
    onRefresh: () -> Unit,
    onMessage: (Int) -> Unit,
) {
    val motion = LocalMotion.current
    val context = LocalContext.current

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { onRefresh() }
    var accessGranted by remember { mutableStateOf(hasPhotoAccess(context)) }
    LifecycleResumeEffect(Unit) {
        accessGranted = hasPhotoAccess(context)
        onPauseOrDispose { }
    }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        accessGranted = hasPhotoAccess(context)
        onRefresh()
    }

    // Bursts gather into one cell; inside one, its frames in shooting order.
    val entries = remember(items) { items?.let(GalleryEntry::group) }
    val burstEntry = entries?.firstOrNull { it.isBurst && it.burst == route.burst }
    val bursts = remember(entries) { entries.orEmpty().filter { it.isBurst }.associateBy { it.key } }
    val deleteMany: (List<GalleryItem>) -> Unit = { list ->
        onDelete(list) { sender -> consent.launch(IntentSenderRequest.Builder(sender).build()) }
    }

    BackHandler(enabled = route.viewerKey != null) { onRoute(route.copy(viewerKey = null)) }
    BackHandler(enabled = route.grid && route.viewerKey == null && route.burst != null) { onRoute(route.copy(burst = null)) }
    BackHandler(enabled = route.grid && route.viewerKey == null && route.burst == null) { onRoute(GalleryRoute()) }

    // Close the viewer once the last photo is gone; otherwise it shows the next one. A burst
    // deleted (or down to one frame) gives way to the whole gallery.
    LaunchedEffect(items, route.viewerKey, route.burst) {
        if (route.viewerKey != null && items != null && items.isEmpty()) onRoute(route.copy(viewerKey = null))
        if (route.burst != null && entries != null && burstEntry == null) onRoute(route.copy(burst = null, viewerKey = null))
    }

    AnimatedVisibility(route.grid, enter = motion.pageIn(), exit = motion.pageOut()) {
        GalleryGrid(
            entries = if (route.burst != null) burstEntry?.items?.map { GalleryEntry(listOf(it)) } else entries,
            burst = burstEntry.takeIf { route.burst != null },
            onBack = { onRoute(if (route.burst != null) route.copy(burst = null) else GalleryRoute()) },
            onOpen = { entry, origin ->
                if (entry.isBurst) {
                    onRoute(route.copy(burst = entry.burst))
                } else {
                    onRoute(route.copy(viewerKey = entry.key, originX = origin.pivotFractionX, originY = origin.pivotFractionY))
                }
            },
            onShare = { list -> shareMany(context, list, onMessage) },
            onDelete = deleteMany,
            showAccessFooter = !accessGranted && route.burst == null,
            onRequestAccess = { access.launch(photoPermissions()) },
        )
    }

    // Keep the last photo while the viewer animates out.
    var lastKey by remember { mutableStateOf(route.viewerKey) }
    if (route.viewerKey != null) lastKey = route.viewerKey
    val origin = route.origin
    AnimatedVisibility(
        visible = route.viewerKey != null && !items.isNullOrEmpty(),
        enter = motion.detailIn(origin),
        exit = motion.detailOut(origin),
    ) {
        // Across the gallery a burst is one page (its first frame); inside it, every frame.
        val list = if (route.burst != null) burstEntry?.items.orEmpty() else entries.orEmpty().map { it.cover }
        val key = lastKey ?: list.firstOrNull()?.key ?: return@AnimatedVisibility
        key(route.burst) {
            PhotoViewer(
                items = list,
                startKey = key,
                onClose = { onRoute(route.copy(viewerKey = null)) },
                onShowGrid = { onRoute(route.copy(grid = true, viewerKey = null, originX = 0.5f, originY = 0.5f)) },
                onShare = { share(context, it, onMessage) },
                onOpenWith = { openWith(context, it, onMessage) },
                // Deleting a burst's cover across the gallery deletes the burst, as it shows as one.
                onDelete = { item -> deleteMany(if (route.burst == null) bursts[item.key]?.items ?: listOf(item) else listOf(item)) },
                burstSize = { item -> if (route.burst == null) bursts[item.key]?.items?.size ?: 1 else 1 },
                onOpenBurst = { item -> bursts[item.key]?.let { onRoute(route.copy(grid = true, viewerKey = null, burst = it.burst)) } },
            )
        }
    }
}

private fun photoPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/** Full read access to photos. Without it the gallery still shows what this install saved. */
private fun hasPhotoAccess(context: Context): Boolean {
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/** Shares the JPEG when there is one (what people expect to send), otherwise the DNG. */
private fun share(context: Context, item: GalleryItem, onMessage: (Int) -> Unit) {
    val uri = item.primary
    val send = Intent(Intent.ACTION_SEND)
        .setType(context.contentResolver.getType(uri) ?: "image/*")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.action_share)))
    } catch (e: ActivityNotFoundException) {
        onMessage(R.string.msg_no_app)
    }
}

/** Shares several photos at once: the JPEG of each when there is one, else its DNG or video. */
private fun shareMany(context: Context, items: List<GalleryItem>, onMessage: (Int) -> Unit) {
    if (items.isEmpty()) return
    if (items.size == 1) return share(context, items.first(), onMessage)
    val uris = ArrayList(items.map { it.primary })
    val type = when {
        items.all { it.isVideo } -> "video/*"
        items.none { it.isVideo } -> "image/*"
        else -> "*/*"
    }
    val send = Intent(Intent.ACTION_SEND_MULTIPLE)
        .setType(type)
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.action_share)))
    } catch (e: ActivityNotFoundException) {
        onMessage(R.string.msg_no_app)
    }
}

/** Hands the photo to another app, the DNG first when there is one (for raw editors). */
private fun openWith(context: Context, item: GalleryItem, onMessage: (Int) -> Unit) {
    val uri = item.raw ?: item.primary
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, context.contentResolver.getType(uri) ?: "image/*")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(view, context.getString(R.string.action_open_with)))
    } catch (e: ActivityNotFoundException) {
        onMessage(R.string.msg_no_app)
    }
}

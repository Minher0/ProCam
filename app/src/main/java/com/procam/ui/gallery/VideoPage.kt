package com.procam.ui.gallery

import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.procam.R
import com.procam.camera.Format
import com.procam.gallery.GalleryItem
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass
import com.procam.ui.theme.ProType
import kotlinx.coroutines.delay

/**
 * A video in the viewer: its poster frame (zoom and drag-to-close as for photos) with a play
 * button; playing swaps in the system video player. A tap pauses or resumes; swiping to another
 * page stops it. Touches stay with Compose, so the pager keeps working over the video.
 */
@Composable
internal fun VideoPage(
    item: GalleryItem,
    active: Boolean,
    onTap: () -> Unit,
    onZoomChange: (Boolean) -> Unit,
    onDismissProgress: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = LocalMotion.current
    val uri = item.video ?: return
    var started by remember(item.key) { mutableStateOf(false) }
    var playing by remember(item.key) { mutableStateOf(false) }
    var player by remember(item.key) { mutableStateOf<VideoView?>(null) }
    var position by remember(item.key) { mutableLongStateOf(0L) }
    var duration by remember(item.key) { mutableLongStateOf(item.durationMs) }
    var progress by remember(item.key) { mutableFloatStateOf(0f) }
    val tap by rememberUpdatedState(onTap)

    LaunchedEffect(active) {
        if (!active) {
            player?.stopPlayback()
            started = false
            playing = false
            progress = 0f
            position = 0L
        }
    }
    LaunchedEffect(playing, player) {
        val p = player ?: return@LaunchedEffect
        while (playing) {
            position = p.currentPosition.toLong()
            if (p.duration > 0) duration = p.duration.toLong()
            progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            delay(100)
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (!started) {
            ZoomablePhoto(item, active, onTap, onZoomChange, onDismissProgress, onDismiss)
        } else {
            Box(Modifier.fillMaxSize().background(ProColors.Black), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            isClickable = false
                            isFocusable = false
                            setOnCompletionListener {
                                playing = false
                                progress = 1f
                            }
                            setVideoURI(uri)
                            start()
                            player = this
                        }
                    },
                    modifier = Modifier.wrapContentSize(),
                )
                // Taps here, not in the VideoView: the pager still gets horizontal swipes.
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(item.key) {
                            detectTapGestures(onTap = {
                                val p = player ?: return@detectTapGestures
                                if (playing) p.pause() else p.start()
                                playing = !playing
                                tap()
                            })
                        },
                )
            }
        }
        val playDescription = stringResource(if (playing) R.string.cd_pause else R.string.cd_play)
        AnimatedVisibility(
            !playing,
            enter = motion.fadeInEffect(),
            exit = motion.fadeOutEffect(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Box(
                Modifier
                    .size(72.dp)
                    .glass(CircleShape, LocalGlass.current)
                    .pointerInput(item.key) {
                        detectTapGestures(onTap = {
                            val p = player
                            if (!started || p == null) {
                                started = true
                            } else {
                                if (progress >= 1f) p.seekTo(0)
                                p.start()
                            }
                            playing = true
                        })
                    }
                    .semantics {
                        role = Role.Button
                        contentDescription = playDescription
                        onClick { started = true; playing = true; true }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = ProColors.Label, modifier = Modifier.size(40.dp))
            }
        }
        if (started) {
            PlaybackBar(
                position = position, duration = duration, progress = progress, playing = playing,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 132.dp),
            )
        }
    }
    DisposableEffect(item.key) {
        onDispose { player?.stopPlayback() }
    }
}

/** Elapsed time, a thin amber progress line, total time. */
@Composable
private fun PlaybackBar(position: Long, duration: Long, progress: Float, playing: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null,
            tint = ProColors.Label, modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(Format.duration(position / 1000), style = ProType.Caption, color = ProColors.Label)
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier
                .weight(1f)
                .height(4.dp)
                .drawBehind {
                    val r = CornerRadius(size.height / 2f)
                    drawRoundRect(ProColors.Label.copy(alpha = 0.3f), cornerRadius = r)
                    drawRoundRect(ProColors.Safelight, Offset.Zero, Size(size.width * progress, size.height), r)
                },
        )
        Spacer(Modifier.width(10.dp))
        Text(Format.duration(duration / 1000), style = ProType.Caption, color = ProColors.Label2)
    }
}

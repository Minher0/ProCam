package com.procam.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.ModeNight
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Timer10
import androidx.compose.material.icons.outlined.Timer3
import androidx.compose.material.icons.outlined.VideoStable
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.procam.R
import com.procam.camera.CaptureFormat
import com.procam.camera.FlashMode
import com.procam.camera.TimerDelay
import com.procam.camera.VideoCodec
import com.procam.camera.VideoResolution
import com.procam.camera.VideoSize
import com.procam.camera.AspectRatio
import android.util.Size
import com.procam.camera.VideoSpec
import kotlin.math.roundToInt
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.RowScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.procam.ui.theme.GlassSurface
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.GlassVariant
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass
import com.procam.ui.theme.glassPress

/** What the top bar shows in the video modes. */
@Immutable
data class VideoBarState(
    /** The format that will really be recorded. */
    val active: VideoSpec?,
    /** What this camera and the encoders can record: frame rates and codecs per size. */
    val support: Map<VideoSize, Map<Int, Set<VideoCodec>>>,
    /** Slow-motion rates and codecs per size (empty in Pro video). */
    val slowMotion: Map<VideoSize, Map<Int, Set<VideoCodec>>> = emptyMap(),
    /** Pro video on a phone whose 60 fps / slow motion need the auto-only high-speed mode. */
    val highSpeedInVideoMode: Boolean = false,
)

/** Shape and pixel count of the next photo, as the camera lists its sizes. */
@Immutable
data class PhotoFrameState(
    val ratio: AspectRatio,
    /** Shapes this camera offers JPEGs in. */
    val ratios: List<AspectRatio>,
    val jpegSize: Size?,
    val rawSize: Size?,
)

/**
 * The stabilisation switches; a null switch is not offered (lens without OIS, stills and EIS).
 * The applied values are what the camera reports for the last frame: they show whether the phone
 * honours the switch. [eisInViewfinder]: the camera steadies the preview too, not only the file.
 */
@Immutable
data class StabilizationState(
    val ois: Boolean?,
    val eis: Boolean?,
    val oisApplied: Boolean? = null,
    val eisApplied: Boolean? = null,
    val eisInViewfinder: Boolean = false,
    /**
     * Filming for Gyroflow: EIS is off and locked (Settings › Video); OIS is off unless chosen,
     * its movements recorded ([oisRecorded]) or estimated from the gyroscope.
     */
    val gyroflow: Boolean = false,
    /** The camera reports the lens's OIS movements: filming for Gyroflow, OIS can stay on. */
    val oisRecorded: Boolean = false,
) {
    val any: Boolean get() = ois == true || eis == true
}

/** Height of the floating top bar, which the viewfinder's own overlays keep clear of. */
val TopBarHeight = 60.dp

/**
 * Top bar floating over the picture on three glass capsules: flash, timer, the format chip (centre, the one thing a RAW shooter checks
 * before every shot; the video format in the video modes), stabilisation (Pro and video) and
 * settings. Icons counter-rotate with the phone via [iconRotation].
 */
@Composable
fun TopBar(
    flash: FlashMode,
    hasFlash: Boolean,
    timer: TimerDelay,
    format: CaptureFormat,
    rawSupported: Boolean,
    iconRotation: () -> Float,
    onFlash: () -> Unit,
    onTimer: () -> Unit,
    onFormat: (CaptureFormat) -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    initialMenuOpen: Boolean = false,
    video: VideoBarState? = null,
    onVideo: (VideoSpec) -> Unit = {},
    stabilization: StabilizationState? = null,
    onStabilization: (StabilizationState) -> Unit = {},
    /** While recording: the format and the camera cannot change. */
    locked: Boolean = false,
    initialStabilizationOpen: Boolean = false,
    photo: PhotoFrameState? = null,
    onPhotoRatio: (AspectRatio) -> Unit = {},
    /** An update is waiting: a small accent dot on the settings button. */
    settingsBadge: Boolean = false,
    /** Photo mode: night mode on or off (in the stabilisation's place); null elsewhere. */
    night: Boolean? = null,
    onNight: () -> Unit = {},
) {
    var menuOpen by remember { mutableStateOf(initialMenuOpen) }
    var stabOpen by remember { mutableStateOf(initialStabilizationOpen) }
    Row(
        modifier.fillMaxWidth().height(TopBarHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left: the two lighting/timing controls share one glass capsule.
        GlassGroup {
        if (hasFlash) {
            val (icon, state) = when (flash) {
                FlashMode.OFF -> Icons.Outlined.FlashOff to R.string.flash_off
                FlashMode.AUTO -> Icons.Outlined.FlashAuto to R.string.flash_auto
                FlashMode.ON -> Icons.Outlined.FlashOn to R.string.flash_on
                FlashMode.TORCH -> Icons.Outlined.FlashlightOn to R.string.flash_torch
            }
            // Night bursts never fire the flash.
            BarIcon(
                icon, stringResource(R.string.cd_flash), stringResource(state), active = flash != FlashMode.OFF && night != true,
                rotation = iconRotation, enabled = night != true, onClick = onFlash,
            )
        }
        val (timerIcon, timerState) = when (timer) {
            TimerDelay.OFF -> Icons.Outlined.Timer to R.string.timer_off
            TimerDelay.THREE -> Icons.Outlined.Timer3 to R.string.timer_3
            TimerDelay.TEN -> Icons.Outlined.Timer10 to R.string.timer_10
        }
        BarIcon(timerIcon, stringResource(R.string.cd_timer), stringResource(timerState), active = timer != TimerDelay.OFF, rotation = iconRotation, enabled = !locked, onClick = onTimer)
        }

        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (video != null) {
                VideoChip(video.active, enabled = !locked, onClick = { menuOpen = true })
                TopMenu(expanded = menuOpen && !locked, onDismiss = { menuOpen = false }) {
                    VideoMenuContent(video, onVideo)
                }
            } else {
                FormatChip(format, rawSupported, photo, onClick = { menuOpen = true })
                FormatMenu(
                    expanded = menuOpen,
                    current = format,
                    rawSupported = rawSupported,
                    photo = photo,
                    onSelect = { onFormat(it) },
                    onRatio = onPhotoRatio,
                    onDismiss = { menuOpen = false },
                )
            }
        }

        // Right: the mode's own option (stabilisation, or night in Photo) and the settings.
        GlassGroup {
        if (stabilization != null) {
            Box {
                BarIcon(
                    Icons.Outlined.VideoStable, stringResource(R.string.cd_stabilization),
                    stringResource(if (stabilization.any) R.string.stab_state_on else R.string.stab_state_off),
                    active = stabilization.any, rotation = iconRotation, enabled = !locked, onClick = { stabOpen = true },
                )
                // Right edge 8 dp from the screen's: past the settings button (48 dp), less the bar padding.
                TopMenu(expanded = stabOpen && !locked, onDismiss = { stabOpen = false }, alignment = Alignment.TopEnd, offsetX = 48) {
                    StabilizationMenuContent(stabilization, onStabilization)
                }
            }
        } else if (night != null) {
            BarIcon(
                Icons.Outlined.ModeNight, stringResource(R.string.cd_night),
                stringResource(if (night) R.string.night_on else R.string.night_off),
                active = night, rotation = iconRotation, enabled = !locked, onClick = onNight,
            )
        }
        Box {
            BarIcon(
                Icons.Outlined.Settings, stringResource(R.string.cd_settings),
                if (settingsBadge) stringResource(R.string.cd_update_available) else null,
                active = false, rotation = iconRotation, onClick = onSettings,
            )
            if (settingsBadge) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 10.dp, end = 10.dp)
                        .size(8.dp)
                        .background(ProColors.Accent, androidx.compose.foundation.shape.CircleShape),
                )
            }
        }
        }
    }
}

/** Neighbouring controls grouped on one glass capsule, as Apple groups related toolbar items. */
@Composable
private fun GlassGroup(content: @Composable RowScope.() -> Unit) {
    GlassSurface(ProShapes.Pill) {
        Row(Modifier.padding(2.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/**
 * A glass bar button, 44 dp. Active: the accent fills the button and the glyph turns black
 * (14.3:1), Apple's "colour the background, not the symbol"; an accent glyph on clear glass over a
 * bright scene would fall to 2.2:1.
 */
@Composable
private fun BarIcon(
    icon: ImageVector,
    description: String,
    state: String?,
    active: Boolean,
    rotation: () -> Float,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val motion = LocalMotion.current
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (active && enabled) GlassTokens.ActiveFill else Color.Transparent, motion.defaultEffects(), label = "barIconFill")
    val glyph by animateColorAsState(if (active && enabled) GlassTokens.ActiveGlyph else ProColors.Label, motion.defaultEffects(), label = "barIconGlyph")
    Box(
        Modifier
            .size(44.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .glassPress(interaction, CircleShape, enabled)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = { motion.iconIn() togetherWith motion.iconOut() },
            label = "barIcon",
        ) { i ->
            Icon(
                i, contentDescription = null,
                tint = glyph,
                modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = rotation() },
            )
        }
    }
}

/**
 * The format on its glass capsule: "RAW" as an accent badge with black letters when a DNG is
 * written (the accent on the background again), then "+ JPEG" and the pixel count in white.
 */
@Composable
private fun FormatChip(format: CaptureFormat, rawSupported: Boolean, photo: PhotoFrameState?, onClick: () -> Unit) {
    val effective = if (format.raw && !rawSupported) CaptureFormat.JPEG else format
    // Pixel count of the main file: the JPEG, or the DNG when shooting RAW alone.
    val pixels = (if (effective.jpeg) photo?.jpegSize else photo?.rawSize)?.let { megapixels(it) }
    val rest = buildString {
        if (effective.raw && effective.jpeg) append("+ ")
        if (effective.jpeg) append("JPEG")
        if (pixels != null) append(" \u00B7 $pixels")
    }
    val description = stringResource(R.string.cd_format)
    val state = formatName(effective)
    GlassChip(description, state, enabled = true, onClick = onClick) {
        if (effective.raw) {
            Text(
                "RAW",
                style = ProType.Footnote.copy(fontWeight = FontWeight.Bold),
                color = GlassTokens.ActiveGlyph,
                modifier = Modifier
                    .background(GlassTokens.ActiveFill, RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
            if (rest.isNotEmpty()) Spacer(Modifier.width(6.dp))
        }
        Text(rest, style = ProType.Footnote.copy(fontWeight = FontWeight.SemiBold), color = ProColors.Label)
    }
}

/** A glass capsule carrying words, 40 dp high inside a 48 dp target. */
@Composable
private fun GlassChip(
    description: String,
    state: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .height(48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clickable(interaction, indication = null, enabled = enabled, role = Role.DropdownList, onClick = onClick)
            .semantics {
                contentDescription = description
                stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        GlassSurface(ProShapes.Pill, Modifier.height(40.dp).glassPress(interaction, ProShapes.Pill, enabled), carriesText = true) {
            Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, content = content)
        }
    }
}

@Composable
private fun formatName(f: CaptureFormat) = stringResource(
    when (f) {
        CaptureFormat.JPEG -> R.string.format_jpeg
        CaptureFormat.RAW -> R.string.format_raw
        CaptureFormat.RAW_JPEG -> R.string.format_raw_jpeg
    },
)

/**
 * The photo format menu: JPEG, RAW or both, with what each is for. A lens without RAW offers
 * JPEG only and says why.
 */
@Composable
private fun FormatMenu(
    expanded: Boolean,
    current: CaptureFormat,
    rawSupported: Boolean,
    photo: PhotoFrameState?,
    onSelect: (CaptureFormat) -> Unit,
    onRatio: (AspectRatio) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = LocalHaptics.current
    TopMenu(expanded = expanded, onDismiss = onDismiss) {
        val options = if (rawSupported) CaptureFormat.entries else listOf(CaptureFormat.JPEG)
        options.forEach { f ->
            val selected = f == current || (!rawSupported && f == CaptureFormat.JPEG)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(ProShapes.MenuRow)
                    .clickable(role = Role.RadioButton) {
                        haptics.perform(Haptic.PRESS)
                        onSelect(f)
                    }
                    .semantics { this.selected = selected }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(formatName(f), style = ProType.Headline, color = ProColors.Label)
                    Text(
                        stringResource(
                            when (f) {
                                CaptureFormat.JPEG -> R.string.format_jpeg_detail
                                CaptureFormat.RAW -> R.string.format_raw_detail
                                CaptureFormat.RAW_JPEG -> R.string.format_raw_jpeg_detail
                            },
                        ),
                        style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                        color = ProColors.Label2,
                    )
                }
                Spacer(Modifier.width(12.dp))
                if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = ProColors.Accent)
                else Spacer(Modifier.size(24.dp))
            }
        }
        if (!rawSupported) {
            Text(
                stringResource(R.string.format_raw_unsupported),
                style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = ProColors.Label2,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (photo != null) PhotoFrameSection(current, rawSupported, photo, onRatio)
    }
}

/** Aspect ratio of the stills, and the exact size and pixel count of each file the shot writes. */
@Composable
private fun PhotoFrameSection(
    current: CaptureFormat,
    rawSupported: Boolean,
    photo: PhotoFrameState,
    onRatio: (AspectRatio) -> Unit,
) {
    val effective = if (current.raw && !rawSupported) CaptureFormat.JPEG else current
    val note = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal)
    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
        MenuLabel(stringResource(R.string.aspect_ratio))
        Segmented(
            AspectRatio.entries.map { it to 0 }, photo.ratio,
            onSelect = onRatio,
            // A DNG holds the whole sensor: shape only applies to the JPEG.
            enabled = { effective.jpeg && it in photo.ratios },
        ) { r, _ -> Text(r.label) }
        Spacer(Modifier.height(10.dp))
        if (effective.jpeg) photo.jpegSize?.let {
            Text("JPEG \u00B7 ${megapixels(it)} \u00B7 ${it.width} \u00D7 ${it.height}", style = ProType.Footnote, color = ProColors.Label)
        }
        if (effective.raw) photo.rawSize?.let {
            Text("DNG \u00B7 ${megapixels(it)} \u00B7 ${it.width} \u00D7 ${it.height}", style = ProType.Footnote, color = ProColors.Accent)
            Text(stringResource(R.string.ratio_raw_note), style = note, color = ProColors.Label2)
        }
    }
}

/** "12,5 MP" in the reader's locale. */
@Composable
private fun megapixels(size: Size): String =
    stringResource(R.string.megapixels, String.format(java.util.Locale.getDefault(), "%.1f", size.width.toLong() * size.height / 1e6))

/**
 * Pull-down panel anchored under the top bar. Grows from its anchor (scale 0.95 -> 1, fastSpatial)
 * and stays mounted while it fades out.
 */
@Composable
private fun TopMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    alignment: Alignment = Alignment.TopCenter,
    offsetX: Int = 0,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = LocalMotion.current
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = expanded
    if (!visible.currentState && !visible.targetState) return
    val origin = if (alignment == Alignment.TopEnd) TransformOrigin(0.9f, 0f) else TransformOrigin(0.5f, 0f)
    val density = LocalDensity.current
    val offset = with(density) { IntOffset(offsetX.dp.roundToPx(), 44.dp.roundToPx()) }
    Popup(
        alignment = alignment,
        offset = offset,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(visibleState = visible, enter = motion.popupIn(origin), exit = motion.popupOut(origin)) {
            Column(
                Modifier
                    .widthIn(min = 280.dp, max = 340.dp)
                    .glass(ProShapes.Menu, LocalGlass.current, GlassVariant.Regular)
                    .padding(6.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun VideoChip(spec: VideoSpec?, enabled: Boolean, onClick: () -> Unit) {
    val text = spec?.let {
        val ratio = if (it.ratio != AspectRatio.R16_9) " ${it.ratio.label}" else ""
        val rate = if (it.slowMotion > 0) stringResource(R.string.video_chip_slow, it.slowFactor)
        else stringResource(R.string.video_fps_value, it.fps)
        "${it.resolution.label}$ratio \u00B7 $rate"
    }
        ?: stringResource(R.string.mode_video)
    GlassChip(stringResource(R.string.cd_video_format), text, enabled, onClick) {
        // The video mode's mark: a small red dot, as a recorder's.
        Box(Modifier.size(6.dp).background(ProColors.Signal, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, style = ProType.Footnote.copy(fontWeight = FontWeight.SemiBold), color = ProColors.Label)
    }
}

/** Size, frame rate and codec; values the camera cannot record with the others are greyed out. */
@Composable
private fun VideoMenuContent(video: VideoBarState, onVideo: (VideoSpec) -> Unit) {
    val spec = video.active ?: return
    val slow = spec.slowMotion > 0
    // In slow motion the sizes and codecs on offer are the high-speed ones.
    val support = if (slow) video.slowMotion.mapValues { (_, rates) -> rates.filterKeys { it == spec.slowMotion } }.filterValues { it.isNotEmpty() }
    else video.support
    val rateKey = if (slow) spec.slowMotion else spec.fps
    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
        MenuLabel(stringResource(R.string.aspect_ratio))
        Segmented(
            AspectRatio.entries.map { it to 0 }, spec.ratio,
            onSelect = { onVideo(spec.copy(ratio = it)) },
            enabled = { r -> support.keys.any { it.ratio == r } },
        ) { r, _ -> Text(r.label) }
        Spacer(Modifier.height(12.dp))
        MenuLabel(stringResource(R.string.video_resolution))
        Segmented(
            VideoResolution.entries.map { it to 0 }, spec.resolution,
            onSelect = { onVideo(spec.copy(resolution = it)) },
            enabled = { VideoSize(spec.ratio, it) in support },
        ) { r, _ -> Text(r.label) }
        Spacer(Modifier.height(12.dp))
        MenuLabel(stringResource(R.string.video_frame_rate))
        Segmented(
            VideoSpec.FRAME_RATES.map { it to 0 }, spec.fps,
            onSelect = { onVideo(spec.copy(fps = it)) },
            enabled = { !slow && support[spec.size]?.containsKey(it) == true },
        ) { f, _ -> Text(f.toString()) }
        if (video.slowMotion.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            MenuLabel(stringResource(R.string.video_slow_motion))
            Segmented(
                (listOf(0) + VideoSpec.SLOW_MOTION_RATES).map { it to 0 }, spec.slowMotion,
                onSelect = { onVideo(spec.copy(slowMotion = it)) },
                enabled = { rate -> rate == 0 || video.slowMotion.values.any { it.containsKey(rate) } },
            ) { rate, _ ->
                Text(
                    if (rate == 0) stringResource(R.string.video_slow_off) else "\u00D7${rate / VideoSpec.SLOW_MOTION_PLAYBACK} ($rate)",
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        MenuLabel(stringResource(R.string.video_codec))
        Segmented(
            VideoCodec.entries.map { it to 0 }, spec.codec,
            onSelect = { onVideo(spec.copy(codec = it)) },
            enabled = { support[spec.size]?.get(rateKey)?.contains(it) == true },
        ) { c, _ -> Text(c.label) }
        Spacer(Modifier.height(10.dp))
        val mbps = spec.bitRate / 1_000_000.0
        val mbPerMinute = (spec.bitRate / 8.0 * 60 / 1_000_000).roundToInt()
        val modeNote = when {
            slow -> stringResource(R.string.video_slow_note, spec.slowMotion, spec.slowFactor) + "\n"
            spec.highSpeedFps > 0 -> stringResource(R.string.video_high_speed_note, spec.fps) + "\n"
            video.highSpeedInVideoMode -> stringResource(R.string.video_pro_high_speed_note) + "\n"
            else -> ""
        }
        Text(
            modeNote + "${spec.width} \u00D7 ${spec.height} \u00B7 " +
                stringResource(R.string.video_bitrate, mbps.roundToInt(), mbPerMinute) + "\n" +
                stringResource(if (spec.codec == VideoCodec.HEVC) R.string.video_codec_hevc_detail else R.string.video_codec_h264_detail),
            style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
            color = ProColors.Label2,
        )
    }
}

@Composable
private fun MenuLabel(text: String) {
    Text(text, style = ProType.Subhead, color = ProColors.Label2, modifier = Modifier.padding(start = 2.dp, bottom = 6.dp))
}

/** Optical and electronic stabilisation, each with what it does and when to turn it off. */
@Composable
private fun StabilizationMenuContent(state: StabilizationState, onChange: (StabilizationState) -> Unit) {
    Text(
        stringResource(R.string.stab_title),
        style = ProType.Headline, color = ProColors.Label,
        modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
    )
    MenuToggle(
        title = stringResource(R.string.stab_ois),
        detail = stringResource(
            when {
                state.ois == null -> R.string.stab_unavailable
                state.gyroflow && state.oisRecorded -> R.string.stab_ois_gyroflow
                state.gyroflow -> R.string.stab_ois_gyroflow_estimated
                else -> R.string.stab_ois_detail
            },
        ),
        checked = state.ois == true,
        enabled = state.ois != null,
        status = state.ois?.let { applied(it, state.oisApplied) },
        onChange = { onChange(state.copy(ois = it)) },
    )
    if (state.eis != null || state.ois != null) {
        MenuToggle(
            title = stringResource(R.string.stab_eis),
            detail = stringResource(
                when {
                    state.eis == null -> R.string.stab_eis_unavailable
                    state.gyroflow -> R.string.stab_locked_gyroflow
                    state.eisInViewfinder -> R.string.stab_eis_detail
                    else -> R.string.stab_eis_file_only
                },
            ),
            checked = state.eis == true,
            enabled = state.eis != null && !state.gyroflow,
            status = state.eis?.let { applied(it, state.eisApplied) },
            onChange = { onChange(state.copy(eis = it)) },
        )
    }
}

/**
 * What the camera says it did with the last frame: on, off, or "ignored" when it does not follow
 * the switch. Null when the phone does not report it.
 */
@Composable
private fun applied(wanted: Boolean, applied: Boolean?): Pair<String, Boolean>? = when (applied) {
    null -> null
    wanted -> stringResource(if (applied) R.string.stab_applied_on else R.string.stab_applied_off) to true
    else -> stringResource(if (applied) R.string.stab_ignored_on else R.string.stab_ignored_off) to false
}

@Composable
private fun MenuToggle(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    status: Pair<String, Boolean>? = null,
    onChange: (Boolean) -> Unit,
) {
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(ProShapes.MenuRow)
            .clickable(enabled = enabled, role = Role.Switch) {
                haptics.perform(if (!checked) Haptic.TOGGLE_ON else Haptic.TOGGLE_OFF)
                onChange(!checked)
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = ProType.Body, color = if (enabled) ProColors.Label else ProColors.Label2)
            Text(
                detail,
                style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = ProColors.Label2,
            )
            status?.let { (text, ok) ->
                Text(text, style = ProType.Footnote, color = if (ok) ProColors.Label else ProColors.Signal)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ProColors.Black,
                checkedTrackColor = ProColors.Accent,
                checkedBorderColor = ProColors.Accent,
                uncheckedThumbColor = ProColors.Label,
                uncheckedTrackColor = ProColors.Fill,
                uncheckedBorderColor = ProColors.Fill,
            ),
        )
    }
}

package com.jainz.memc.player

import com.jainz.memc.ui.theme.IosSwitch

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.PhotoSizeSelectActual
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.FitScreen
import android.view.SurfaceView
import android.widget.Toast
import androidx.compose.material.icons.filled.PhotoCamera
import com.jainz.memc.core.DebugRecorder
import com.jainz.memc.ui.components.tvFocusRing
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import com.jainz.memc.BuildConfig
import android.app.Activity
import android.content.Context
import android.graphics.Color as AColor
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jainz.memc.MemcApp
import com.jainz.memc.memc.PerfStats
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.jainz.memc.memc.MemcControl
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.DisposableEffect
import com.jainz.memc.memc.PictureControl
import com.jainz.memc.ui.Format
import com.jainz.memc.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class PanelTab(val label: String) { MOTION("60 fps"), AUDIO("Audio"), SUBTITLES("Subtitles"), VIDEO("Video") }

/** Tabs shown in the side panel. The TV build has no frame interpolation, so no 60 fps tab. */
private val panelTabs: List<PanelTab> get() = if (BuildConfig.TV) PanelTab.entries - PanelTab.MOTION else PanelTab.entries

private fun zoomToMode(zoom: Int) = when (zoom) {
    1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

@UnstableApi
@Composable
fun PlayerScreen(
    state: PlayerState,
    inPip: Boolean,
    resumedAt: Long?,
    seekStepMs: Long,
    subtitleScale: Float,
    defaultZoom: Int,
    onSubtitleScaleChange: (Float) -> Unit,
    onStartOver: () -> Unit,
    onDismissResume: () -> Unit,
    onBack: () -> Unit,
    onPip: () -> Unit,
    memc: MemcControl,
    memcAvailable: Boolean,
    onMemcChange: (enabled: Boolean, fps: Int, quality: Int) -> Unit,
    onExport: () -> Unit,
    onPlayerView: (PlayerView) -> Unit,
    picture: PictureControl,
    onPictureChange: (boost: Float, autoHdr: Boolean) -> Unit,
    hdrMode: Int = HdrMode.AUTO,
    onHdrMode: (Int) -> Unit = {},
    threeD: ThreeDUi? = null,
) {
    val player = state.player
    val activity = LocalContext.current as Activity
    val audio = remember { activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    var controls by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var resizeMode by remember { mutableIntStateOf(zoomToMode(defaultZoom)) }
    var panel by remember { mutableStateOf<PanelTab?>(null) }
    var subScale by remember { mutableFloatStateOf(subtitleScale) }
    var label by remember { mutableStateOf<String?>(null) }
    var labelToken by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    var padAwake by remember { mutableStateOf(false) }

    fun flash(text: String) {
        label = text
        labelToken++
    }

    fun poke() {
        interaction++
    }

    var memcActive by remember { mutableStateOf(false) }
    // What the 60 fps button shows: the setting, not whether frames are being made right now.
    var memcOn by remember { mutableStateOf(memc.enabled) }

    // Seek bar preview pictures.
    val preview = remember { SeekPreview(activity.applicationContext) }
    DisposableEffect(Unit) { onDispose { preview.release() } }
    var previewBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }

    // Sleep timer: a time to pause at (elapsed-realtime clock), or the end of this video.
    var sleepUntil by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var sleepLeftMin by remember { mutableIntStateOf(0) }
    var sleepAtEnd by remember { mutableStateOf(false) }

    // Skip intro: hidden once used on this episode; seeks soon after it teach the show's intro length.
    val intro = remember { IntroSkip(activity.applicationContext) }
    var introSkippedIndex by remember { mutableIntStateOf(-1) }
    var introSkippedAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var introLanding by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    // Geometry: aspect-ratio override (null = the video's own) and zoom (1 = no zoom).
    var aspect by remember { mutableStateOf<Float?>(null) }
    var naturalAspect by remember { mutableFloatStateOf(0f) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var originalSize by remember { mutableStateOf(false) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    fun applyGeometry(view: PlayerView) {
        val frame = view.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        val vs = player.videoSize
        // With the processing pipeline the player doesn't report a usable video size (the view
        // stayed full-screen and the picture was stretched): take the engine's frame size.
        val natural = when {
            memc.procWidth > 0 && memc.procHeight > 0 -> memc.procWidth.toFloat() / memc.procHeight
            vs.width > 0 && vs.height > 0 -> vs.width * vs.pixelWidthHeightRatio / vs.height
            else -> 0f
        }
        naturalAspect = natural
        val ratio = aspect ?: natural
        if (ratio > 0f) frame.setAspectRatio(ratio)
        frame.scaleX = zoomScale
        frame.scaleY = zoomScale
    }

    // The player view resets the aspect ratio whenever the video size changes; re-apply ours after it.
    DisposableEffect(player) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                playerViewRef?.let { v -> v.post { applyGeometry(v) } }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    var fixedW by remember { mutableStateOf(0) }
    var fixedH by remember { mutableStateOf(0) }
    // Position ticker for the seek bar (and the MEMC badge).
    LaunchedEffect(Unit) {
        while (true) {
            // The position is only on screen with the controls or the info panel up.
            // Also while the skip intro button may show, so it appears and hides on time.
            if (controls || panel != null || dragging || (state.showId != null && state.position < IntroSkip.WINDOW_MS)) state.tick()
            memcActive = memc.active && memc.enabled
            // The processing pipeline fits each frame inside the screen surface, bars included,
            // so stretching or re-shaping the view changed nothing. Giving the surface the
            // frame's own size lets Crop, Stretch and the aspect options scale the picture again.
            val surface = playerViewRef?.videoSurfaceView as? SurfaceView
            if (surface != null && memc.procWidth > 0 && (memc.procWidth != fixedW || memc.procHeight != fixedH)) {
                fixedW = memc.procWidth
                fixedH = memc.procHeight
                surface.holder.setFixedSize(fixedW, fixedH)
                DebugRecorder.event("player", "Screen surface set to ${fixedW}x$fixedH")
                playerViewRef?.let { applyGeometry(it) }
            }
            PlayerState.autoHdrActive = picture.autoHdr && picture.fakedHdr
            delay(250)
        }
    }
    // Fresh position the moment the controls or a panel appear (the ticker skips it while hidden).
    LaunchedEffect(controls, panel) {
        if (controls || panel != null) state.tick()
    }
    // Auto-hide controls while playing.
    LaunchedEffect(controls, state.isPlaying, interaction, panel) {
        if (controls && state.isPlaying && panel == null) {
            delay(4_000)
            controls = false
        }
    }
    LaunchedEffect(labelToken) {
        delay(900)
        if (!dragging) label = null
    }
    LaunchedEffect(resumedAt) {
        if (resumedAt != null) {
            delay(7_000)
            onDismissResume()
        }
    }

    LaunchedEffect(scrubbing, (scrubValue / 2_000f).toInt()) {
        if (!scrubbing) {
            previewBitmap = null
            return@LaunchedEffect
        }
        delay(80)
        val uri = player.currentMediaItem?.localConfiguration?.uri
        preview.frameAt(uri, scrubValue.toLong())?.let { previewBitmap = it.asImageBitmap() }
    }

    LaunchedEffect(sleepUntil) {
        if (sleepUntil <= 0L) {
            sleepLeftMin = 0
            return@LaunchedEffect
        }
        while (true) {
            val left = sleepUntil - android.os.SystemClock.elapsedRealtime()
            if (left <= 0L) break
            sleepLeftMin = ((left + 59_999L) / 60_000L).toInt()
            delay(minOf(left, 15_000L))
        }
        player.pause()
        sleepUntil = 0L
        sleepLeftMin = 0
        controls = true
        flash("Sleep timer: paused")
    }
    LaunchedEffect(sleepAtEnd) { player.pauseAtEndOfMediaItems = sleepAtEnd }
    LaunchedEffect(state.isPlaying) {
        val dur = player.duration
        if (!state.isPlaying && sleepAtEnd && dur > 0 && player.currentPosition >= dur - 2_000L) {
            sleepAtEnd = false
            controls = true
            flash("Sleep timer: paused")
        }
    }

    DisposableEffect(player) {
        val introListener = object : androidx.media3.common.Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: androidx.media3.common.Player.PositionInfo,
                newPosition: androidx.media3.common.Player.PositionInfo,
                reason: Int,
            ) {
                if (reason != androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) return
                val show = state.showId ?: return
                if (introSkippedAt == 0L || newPosition.mediaItemIndex != introSkippedIndex) return
                if (android.os.SystemClock.elapsedRealtime() - introSkippedAt > IntroSkip.LEARN_MS) {
                    introSkippedAt = 0L
                    return
                }
                // The skip itself lands exactly here; only a later move corrects it.
                if (newPosition.positionMs == introLanding) return
                intro.adjust(show, newPosition.positionMs - introLanding)
                introLanding = newPosition.positionMs
            }
        }
        player.addListener(introListener)
        onDispose { player.removeListener(introListener) }
    }

    fun seekBy(ms: Long) {
        val target = (player.currentPosition + ms).coerceIn(0, state.duration.coerceAtLeast(0))
        player.seekTo(target)
        flash((if (ms < 0) "« " else "» ") + "${abs(ms) / 1000}s")
    }

    fun brightness(): Float {
        val b = activity.window.attributes.screenBrightness
        return if (b in 0f..1f) b else 0.5f
    }

    fun setBrightness(b: Float) {
        val lp = activity.window.attributes
        lp.screenBrightness = b
        activity.window.attributes = lp
    }

    val debugOn by DebugRecorder.active.collectAsStateWithLifecycle()

    // ---- Remote control (TV variant) ----
    // With the controls hidden the remote drives playback directly; with them shown it moves
    // between the buttons.
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(controls, panel) {
            delay(80) // let the controls or panel appear first
            runCatching {
                when {
                    panel != null -> panelFocus.requestFocus()
                    controls -> playFocus.requestFocus()
                    else -> rootFocus.requestFocus()
                }
            }
        }
    }

    /** Skip intro shows in the first minutes of an episode from a show in the library. */
    fun introVisible(): Boolean =
        state.showId != null && !inPip && !locked && panel == null && !scrubbing &&
            player.currentMediaItemIndex != introSkippedIndex && state.position in 5_000L..IntroSkip.WINDOW_MS

    fun skipIntro() {
        val show = state.showId ?: return
        val len = intro.lengthMs(show)
        val end = (player.duration - 5_000L).coerceAtLeast(0L)
        val target = (player.currentPosition + len).coerceAtMost(end)
        introSkippedIndex = player.currentMediaItemIndex
        introLanding = target
        introSkippedAt = android.os.SystemClock.elapsedRealtime()
        player.seekTo(target)
        flash("Intro skipped")
        poke()
    }

    fun togglePlay() {
        if (state.ended) player.seekTo(0)
        if (player.isPlaying) player.pause() else player.play()
    }

    fun remoteKey(e: KeyEvent): Boolean {
        val down = e.type == KeyEventType.KeyDown
        return when (e.key) {
            Key.MediaPlayPause -> { if (down) togglePlay(); true }
            Key.MediaPlay -> { if (down) player.play(); true }
            Key.MediaPause -> { if (down) player.pause(); true }
            Key.MediaFastForward -> { if (down) seekBy(seekStepMs * 3); true }
            Key.MediaRewind -> { if (down) seekBy(-seekStepMs * 3); true }
            Key.Back -> when {
                panel != null -> { if (down) panel = null; true }
                controls -> { if (down) controls = false; true }
                else -> false
            }
            else -> when {
                panel != null -> false
                controls -> { if (down) poke(); false }
                else -> when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (down) {
                            // OK skips the intro while its button shows, as on other TV apps.
                            if (introVisible()) skipIntro()
                            else {
                                togglePlay()
                                controls = true
                            }
                        }
                        true
                    }
                    Key.DirectionLeft -> { if (down) seekBy(-seekStepMs); true }
                    Key.DirectionRight -> { if (down) seekBy(seekStepMs); true }
                    Key.DirectionUp, Key.DirectionDown -> { if (down) controls = true; true }
                    else -> false
                }
            }
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).then(
            if (BuildConfig.TV) Modifier.focusRequester(rootFocus).onPreviewKeyEvent { remoteKey(it) }.focusable()
            else Modifier
        )
    ) {
        // SurfaceView-backed view: HDR10/HDR10+ frames go straight to the display.
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    // Not while the video is on the glasses: attaching would take the picture
                    // away from them (black glasses until they were reconnected).
                    this.player = if (threeD?.glassesActive == true) null else player
                    setShutterBackgroundColor(AColor.BLACK)
                    setKeepContentOnPlayerReset(true)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                }.also {
                    playerViewRef = it
                    onPlayerView(it)
                }
            },
            update = { view ->
                // On glasses the video is drawn there; this view lets go of the player.
                val wanted = if (threeD?.glassesActive == true) null else player
                if (view.player !== wanted) {
                    view.player = wanted
                    // Letting go clears the player's picture target: give it back to the glasses.
                    if (wanted == null) threeD?.reattachVideo?.invoke()
                }
                view.resizeMode = resizeMode
                applyGeometry(view)
                view.subtitleView?.apply {
                    setApplyEmbeddedFontSizes(false)
                    setStyle(
                        CaptionStyleCompat(
                            AColor.WHITE, AColor.TRANSPARENT, AColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE, AColor.BLACK, null,
                        )
                    )
                    setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subScale)
                    setBottomPaddingFraction(if (controls && !inPip) 0.16f else 0.06f)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPip) {
            // ---- Gestures ----
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(locked, seekStepMs) {
                        detectTapGestures(
                            onTap = {
                                controls = !controls
                                poke()
                            },
                            onDoubleTap = { o ->
                                if (locked) return@detectTapGestures
                                when {
                                    o.x < size.width / 3f -> seekBy(-seekStepMs)
                                    o.x > size.width * 2f / 3f -> seekBy(seekStepMs)
                                    else -> if (player.isPlaying) player.pause() else player.play()
                                }
                            },
                        )
                    }
                    .pointerInput(locked) {
                        if (locked) return@pointerInput
                        var mode = 0 // 0 undecided, 1 seek, 2 brightness, 3 volume
                        var startX = 0f
                        var accX = 0f
                        var accY = 0f
                        var startPos = 0L
                        var target = 0L
                        var startBright = 0.5f
                        var startVol = 0
                        detectDragGestures(
                            onDragStart = { o ->
                                mode = 0; startX = o.x; accX = 0f; accY = 0f
                                startPos = player.currentPosition
                                startBright = brightness()
                                startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                                dragging = true
                            },
                            onDragEnd = {
                                if (mode == 1) player.seekTo(target)
                                dragging = false
                                label = null
                            },
                            onDragCancel = {
                                dragging = false
                                label = null
                            },
                        ) { change, amount ->
                            change.consume()
                            accX += amount.x
                            accY += amount.y
                            if (mode == 0) {
                                if (abs(accX) > 28f && abs(accX) > abs(accY)) mode = 1
                                else if (abs(accY) > 28f) mode = if (startX < size.width / 2f) 2 else 3
                            }
                            when (mode) {
                                1 -> {
                                    // Full screen width = 3 minutes.
                                    val delta = (accX / size.width * 180_000).toLong()
                                    target = (startPos + delta).coerceIn(0, state.duration.coerceAtLeast(0))
                                    val diff = target - startPos
                                    label = (if (diff < 0) "−" else "+") + Format.clock(abs(diff)) +
                                        "   " + Format.clock(target) + " / " + Format.clock(state.duration)
                                }
                                2 -> {
                                    val b = (startBright - accY / size.height * 1.2f).coerceIn(0.01f, 1f)
                                    setBrightness(b)
                                    label = "Brightness ${(b * 100).roundToInt()}%"
                                }
                                3 -> {
                                    val v = (startVol - accY / size.height * maxVolume * 1.2f).roundToInt().coerceIn(0, maxVolume)
                                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                                    label = "Volume ${v * 100 / maxVolume}%"
                                }
                            }
                        }
                    }
                    .pointerInput(locked) {
                        // Pinch to zoom (100-300 %); a pinch back to ~100 % snaps to no zoom.
                        if (locked) return@pointerInput
                        awaitEachGesture {
                            var startScale = zoomScale
                            var multi = false
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    if (!multi) startScale = zoomScale
                                    multi = true
                                    startScale *= event.calculateZoom()
                                    zoomScale = startScale.coerceIn(1f, 3f)
                                    label = "Zoom ${(zoomScale * 100).roundToInt()}%"
                                    dragging = true
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                            if (multi) {
                                if (zoomScale < 1.05f) zoomScale = 1f
                                dragging = false
                                flash("Zoom ${(zoomScale * 100).roundToInt()}%")
                            }
                        }
                    }
            )
        }

        if ((state.buffering || state.prebuffering) && !inPip) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(48.dp), color = Palette.Accent)
                if (state.prebuffering) {
                    Text(
                        "Preparing 60 fps…",
                        style = MaterialTheme.typography.bodySmall, color = Color.White,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        // Gesture feedback pill.
        label?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = controls && !inPip && !locked,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(Modifier.fillMaxSize()) {
                // Top bar
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                        .displayCutoutPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BarIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack)
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(state.title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        state.subtitle?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (debugOn) {
                        BarIcon(Icons.Filled.PhotoCamera, "Save this picture to the debug recording") {
                            DebugRecorder.event("user", "Manual capture at ${player.currentPosition / 1000}s")
                            DebugRecorder.captureVideo("manual") { ok ->
                                Toast.makeText(
                                    activity,
                                    if (ok) "Picture saved to the debug recording" else "Couldn't save a picture (limit reached or no video yet)",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                    // One button, three sizes: Fit (whole picture) -> Crop (fill the screen) ->
                    // Original (the video's own pixels, no scaling) -> Fit.
                    val isOriginal = originalSize
                    val isCrop = !isOriginal && resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    // Labelled, so the current size is always visible (not only in a brief flash).
                    BarPill(
                        when {
                            isCrop -> Icons.Filled.Crop
                            isOriginal -> Icons.Filled.PhotoSizeSelectActual
                            else -> Icons.Filled.FitScreen
                        },
                        when { isCrop -> "Crop"; isOriginal -> "Original"; else -> "Fit" },
                        "Picture size. Tap to change",
                    ) {
                        when {
                            isCrop -> {
                                // Original: one video pixel per screen pixel.
                                val pv = playerViewRef
                                val ratio = aspect ?: naturalAspect
                                val sourceW = state.videoFormat?.width ?: 0
                                val fitW = if (pv != null && ratio > 0f) minOf(pv.width.toFloat(), pv.height * ratio) else 0f
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                zoomScale = if (sourceW > 0 && fitW > 0f) (sourceW / fitW).coerceIn(0.25f, 4f) else 1f
                                originalSize = true
                                flash("Original size")
                            }
                            isOriginal -> {
                                originalSize = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                zoomScale = 1f
                                flash("Fit")
                            }
                            else -> {
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                zoomScale = 1f
                                flash("Crop to fill")
                            }
                        }
                        poke()
                    }
                    if (!BuildConfig.TV) {
                        // Tap: 60 fps on/off. Long press: the 60 fps settings (rate, quality, export).
                        MotionPill(
                            on = memcOn && memcAvailable,
                            active = memcActive,
                            onClick = {
                                if (!memcAvailable) {
                                    flash("60 fps isn't available for this video")
                                } else {
                                    val next = !memc.enabled
                                    memcOn = next
                                    onMemcChange(next, memc.targetFps, memc.quality)
                                    flash(if (next) "60 fps on" else "60 fps off")
                                }
                                poke()
                            },
                            onLongClick = { panel = PanelTab.MOTION },
                        )
                    }
                    BarIcon(Icons.Filled.ClosedCaption, "Subtitles") { panel = PanelTab.SUBTITLES }
                    BarIcon(Icons.Filled.Audiotrack, "Audio") { panel = PanelTab.AUDIO }
                    if (threeD != null) {
                        BarIcon(Icons.Filled.ViewInAr, "3D") { panel = PanelTab.VIDEO }
                        if (!BuildConfig.TV) BarIcon(Icons.Filled.DarkMode, "Turn the screen black") { threeD.onScreenOff(true) }
                    }
                    BarIcon(Icons.Filled.Tune, "Video settings") { panel = PanelTab.VIDEO }
                    BarIcon(Icons.Filled.PictureInPictureAlt, "Picture in picture", onPip)
                }

                // Centre transport
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundButton(Icons.Filled.Replay10, "Back ${seekStepMs / 1000}s", 52) { seekBy(-seekStepMs); poke() }
                    RoundButton(
                        if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (state.isPlaying) "Pause" else "Play",
                        if (BuildConfig.TV) 80 else 72,
                        Modifier.focusRequester(playFocus),
                        primary = true,
                    ) {
                        if (state.ended) player.seekTo(0)
                        if (player.isPlaying) player.pause() else player.play()
                        poke()
                    }
                    RoundButton(Icons.Filled.Forward10, "Forward ${seekStepMs / 1000}s", 52) { seekBy(seekStepMs); poke() }
                }

                // Bottom bar
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                        .displayCutoutPadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    val previewPic = previewBitmap
                    if (scrubbing && previewPic != null) {
                        val frac = (scrubValue / state.duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
                        Box(
                            Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            contentAlignment = androidx.compose.ui.BiasAlignment(frac * 1.6f - 0.8f, 0f),
                        ) {
                            androidx.compose.foundation.Image(
                                bitmap = previewPic,
                                contentDescription = null,
                                modifier = Modifier
                                    .width(176.dp)
                                    .height((176f * previewPic.height / previewPic.width.coerceAtLeast(1)).dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(10.dp)),
                            )
                        }
                    }
                    SeekRow(
                        state = state,
                        scrubbing = scrubbing,
                        scrubValue = scrubValue,
                        onScrub = { scrubbing = true; scrubValue = it; poke() },
                        onScrubEnd = {
                            player.seekTo(scrubValue.toLong())
                            scrubbing = false
                        },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BarIcon(Icons.Filled.Lock, "Lock controls") { locked = true; controls = true; poke() }
                        Spacer(Modifier.weight(1f))
                        if (sleepLeftMin > 0 || sleepAtEnd) {
                            Text(
                                if (sleepAtEnd) "Sleep: end of video" else "Sleep: $sleepLeftMin min",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .background(Color(0x33FFFFFF), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (memcActive) {
                            Text(
                                "MEMC ${memc.targetFps}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.Black,
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .background(Palette.Accent, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        val video = state.videoFormat
                        val hdr = state.hdr()
                        if (video != null) {
                            Text(
                                listOfNotNull(
                                    PlayerState.codecName(video.sampleMimeType),
                                    if (video.height > 0) "${video.height}p" else null,
                                    hdr,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hdr != null) Palette.Accent else Color(0xCCFFFFFF),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (state.hasNext) {
                            TextButton(onClick = { player.seekToNextMediaItem(); poke() }) {
                                Icon(Icons.Filled.SkipNext, null, tint = Color.White)
                                Spacer(Modifier.width(4.dp))
                                Text("Next episode", color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // Locked: only an unlock button.
        if (locked && controls && !inPip) {
            RoundButton(
                Icons.Filled.LockOpen, "Unlock", 48,
                Modifier.align(Alignment.CenterStart).padding(start = 24.dp),
            ) { locked = false; poke() }
        }

        // Skip intro: the first minutes of an episode from a show in the library.
        if (introVisible()) {
            Text(
                if (BuildConfig.TV && !controls) "Press OK to skip intro" else "Skip intro",
                color = Color.Black,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .displayCutoutPadding()
                    .padding(end = 24.dp, bottom = if (controls) 120.dp else 40.dp)
                    .tvFocusRing(RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xEEFFFFFF))
                    .clickable(onClickLabel = "Skip the opening") { skipIntro() }
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }

        // ---- Format badge and stats (bottom left) ----
        if (!inPip) {
            val settings = MemcApp.graph.settings
            val statsWanted by settings.showStats.flow.collectAsStateWithLifecycle()
            val statsOn = statsWanted && !BuildConfig.TV
            val format = state.hdr()?.let {
                when (it) {
                    "HDR10 / HDR10+" -> "HDR"
                    else -> it
                }
            }
            // HDR and Dolby Vision videos announce themselves for a few seconds when they start.
            var announce by remember { mutableStateOf(false) }
            // Once per video (and again if the format changes).
            LaunchedEffect(format, player.currentMediaItemIndex) {
                if (format != null) {
                    announce = true
                    delay(3500)
                    announce = false
                }
            }
            var sample by remember { mutableStateOf<PerfStats.Sample?>(null) }
            LaunchedEffect(statsOn) {
                sample = null
                if (statsOn) {
                    PerfStats.reset()
                    while (true) {
                        PerfStats.sample(activity)?.let { sample = it }
                        delay(1000)
                    }
                }
            }
            // The format badge has its own corner (top right, below the top bar) so it never
            // collides with subtitles, the seek bar or the stats line.
            AnimatedVisibility(
                visible = format != null && announce,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd).displayCutoutPadding().padding(top = 64.dp, end = 24.dp),
            ) {
                FormatBadge(format ?: "")
            }
            val lift = (if (controls) 104.dp else 10.dp) + (if (resumedAt != null) 52.dp else 0.dp)
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = lift),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (statsOn) {
                    val s = sample
                    Text(
                        if (s == null) "Measuring…" else statsLine(s, memc),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 0.sp),
                        color = Color.White,
                        modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // "Resumed at 42:10 · Start over"
        if (resumedAt != null && !inPip) {
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 24.dp, bottom = if (controls) 110.dp else 28.dp)
                    .background(Color(0xCC1E222A), RoundedCornerShape(24.dp))
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Resumed at ${Format.clock(resumedAt)}", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onStartOver) { Text("Start over", color = Palette.Accent) }
            }
        }

        // ---- Settings panel (Audio / Subtitles / Video) ----
        val openTab = panel
        if (openTab != null && !inPip) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x66000000))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { panel = null }
            )
            Column(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    // About a third of the screen, so most of the picture stays visible.
                    .fillMaxWidth(0.4f)
                    .widthIn(min = 320.dp, max = 420.dp)
                    .background(Color(0xF2121418), RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .displayCutoutPadding()
                    .padding(top = 12.dp, start = 16.dp, end = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    panelTabs.forEach { t ->
                        FilterChip(
                            selected = t == openTab,
                            onClick = { panel = t },
                            label = { Text(t.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Palette.AccentDim,
                                selectedLabelColor = Palette.Accent,
                                labelColor = Color.White,
                            ),
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    BarIcon(Icons.Filled.Close, "Close") { panel = null }
                }
                LazyColumn(Modifier.weight(1f).padding(top = 8.dp).focusRequester(panelFocus).focusGroup()) {
                    when (openTab) {
                        PanelTab.MOTION -> item {
                            MotionTab(
                                memc = memc,
                                memcAvailable = memcAvailable,
                                onMemcChange = { on, fps, q ->
                                    memcOn = on
                                    onMemcChange(on, fps, q)
                                },
                                onExport = onExport,
                            )
                        }
                        PanelTab.AUDIO -> item { AudioTab(state) }
                        PanelTab.SUBTITLES -> item {
                            SubtitlesTab(state, subScale) {
                                subScale = it
                                onSubtitleScaleChange(it)
                            }
                        }
                        PanelTab.VIDEO -> item {
                            VideoTab(
                                state,
                                resizeMode = resizeMode,
                                onResize = { resizeMode = it },
                                aspect = aspect,
                                onAspect = { aspect = it },
                                zoom = zoomScale,
                                onZoom = { zoomScale = it },
                                picture = picture,
                                onPictureChange = onPictureChange,
                                memc = memc,
                                memcAvailable = memcAvailable,
                                onMemcChange = onMemcChange,
                                onExport = onExport,
                                hdrMode = hdrMode,
                                onHdrMode = onHdrMode,
                                threeD = threeD,
                                sleepLeftMin = sleepLeftMin,
                                sleepAtEnd = sleepAtEnd,
                                onSleep = { m ->
                                    when {
                                        m < 0 -> {
                                            sleepUntil = 0L
                                            sleepAtEnd = true
                                            flash("Pauses at the end of this video")
                                        }
                                        m == 0 -> {
                                            sleepUntil = 0L
                                            sleepAtEnd = false
                                            flash("Sleep timer off")
                                        }
                                        else -> {
                                            sleepAtEnd = false
                                            sleepUntil = android.os.SystemClock.elapsedRealtime() + m * 60_000L
                                            flash("Pauses in $m min")
                                        }
                                    }
                                },
                            )
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }

        state.error?.let { err ->
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
                    .background(Color(0xEE15181D), RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Playback problem", style = MaterialTheme.typography.titleMedium, color = Color.White)
                Text(err, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 10.dp)) {
                    TextButton(onClick = { state.error = null; player.prepare(); player.play() }) { Text("Retry") }
                    TextButton(onClick = onBack) { Text("Close") }
                }
            }
        }

        // Black touch pad: video on the glasses, or the screen turned black. Holding wakes it;
        // with glasses the controls then show over black and the pad returns when they hide.
        if (threeD != null && threeD.blackout && !padAwake && !inPip) {
            TouchPad(threeD, player, audio) {
                if (threeD.screenOff) threeD.onScreenOff(false) else padAwake = true
                controls = true
                poke()
            }
        }
    }
    LaunchedEffect(controls, panel, threeD?.glassesActive) {
        if (!controls && panel == null) padAwake = false
    }
}

/**
 * Clock, seek bar and time left. Its own composable so the position ticking four times a
 * second redraws only this row, not the whole control overlay.
 */
@Composable
private fun SeekRow(
    state: PlayerState,
    scrubbing: Boolean,
    scrubValue: Float,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
) {
    val dur = state.duration.coerceAtLeast(1L).toFloat()
    val shown = if (scrubbing) scrubValue else state.position.toFloat()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(Format.clock(shown.toLong()), color = Color.White, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = shown.coerceIn(0f, dur),
            onValueChange = onScrub,
            onValueChangeFinished = onScrubEnd,
            valueRange = 0f..dur,
            colors = SliderDefaults.colors(
                thumbColor = Palette.Accent,
                activeTrackColor = Palette.Accent,
                inactiveTrackColor = Color(0x55FFFFFF),
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(
            "-" + Format.clock((state.duration - shown.toLong()).coerceAtLeast(0)),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun BarIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.tvFocusRing(CircleShape)) { Icon(icon, description, tint = Color.White) }
}

/** Top-bar button with a word next to the icon, for settings whose current value matters. */
@Composable
private fun BarPill(icon: ImageVector, label: String, description: String, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(horizontal = 4.dp)
            .height(36.dp)
            .tvFocusRing(RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xCC15181D))
            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(18.dp))
            .clickable(onClickLabel = description, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun RoundButton(
    icon: ImageVector,
    description: String,
    sizeDp: Int,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    // The main play/pause button is amber so the eye finds it first.
    Box(
        modifier
            .size(sizeDp.dp)
            .background(if (primary) Palette.Accent else Color(0x55000000), CircleShape)
            .tvFocusRing(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = if (primary) Palette.Canvas else Color.White, modifier = Modifier.size((sizeDp * 0.55f).dp))
    }
}

// ---- Panel tabs -------------------------------------------------------------------

@Composable
private fun PanelHeading(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = Palette.TextFaint,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

@UnstableApi
@Composable
private fun TrackList(state: PlayerState, type: Int) {
    val player = state.player
    val groups = state.tracks.groups.filter { it.type == type }
    val textDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val anySelected = groups.any { it.isSelected }

    Column {
        if (type == C.TRACK_TYPE_TEXT) {
            TrackRow("Off", null, selected = textDisabled || !anySelected, supported = true) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }
        }
        groups.forEach { group ->
            for (i in 0 until group.length) {
                val f = group.getTrackFormat(i)
                val forced = (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
                val detail = listOfNotNull(
                    PlayerState.codecName(f.sampleMimeType),
                    PlayerState.channels(f.channelCount),
                    if (forced) "Forced" else null,
                ).joinToString(" · ")
                TrackRow(
                    PlayerState.language(f),
                    detail,
                    selected = group.isTrackSelected(i) && !(type == C.TRACK_TYPE_TEXT && textDisabled),
                    supported = group.isTrackSupported(i, /* allowExceedsCapabilities = */ true),
                ) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        if (groups.isEmpty()) {
            Text(
                if (type == C.TRACK_TYPE_TEXT) "This video has no subtitle tracks." else "No audio tracks found.",
                color = Palette.TextDim,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

@UnstableApi
@Composable
private fun AudioTab(state: PlayerState) {
    Column {
        PanelHeading("Audio track")
        TrackList(state, C.TRACK_TYPE_AUDIO)
        state.audioDecoder?.let { ad ->
            PanelHeading("Decoder")
            Text(
                ad + if (ad.contains("ffmpeg", true)) "  (FFmpeg)" else "  (phone)",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextDim,
            )
        }
        Text(
            "Default audio language and the FFmpeg option are in Settings → Audio.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@UnstableApi
@Composable
private fun SubtitlesTab(state: PlayerState, scale: Float, onScale: (Float) -> Unit) {
    Column {
        PanelHeading("Subtitle track")
        TrackList(state, C.TRACK_TYPE_TEXT)
        val delayMs = state.subtitleDelayMs
        PanelHeading(
            if (delayMs == 0L) "Timing  ·  in sync"
            else "Timing  ·  " + String.format(java.util.Locale.US, "%+.2f s", delayMs / 1000f)
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            listOf(-1_000L to "−1 s", -250L to "−0.25 s", 250L to "+0.25 s", 1_000L to "+1 s").forEach { (step, label) ->
                FilterChip(
                    selected = false,
                    onClick = { state.setSubtitleDelay((delayMs + step).coerceIn(-30_000L, 30_000L)) },
                    label = { Text(label) },
                )
            }
            FilterChip(
                selected = delayMs == 0L,
                onClick = { state.setSubtitleDelay(0L) },
                label = { Text("Reset") },
            )
        }
        Text(
            "Plus shows the subtitles later, minus shows them earlier. Resets for each video.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
        )
        PanelHeading("Size  ${(scale * 100).roundToInt()}%")
        Slider(
            value = scale,
            onValueChange = { onScale((it * 10).roundToInt() / 10f) },
            valueRange = 0.6f..2f,
            colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent),
        )
        Text(
            "Subtitle files named like the video (Movie.srt, Movie.en.srt, Movie.ass) in the same folder load automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
        )
    }
}

/** HDR output for this video: Auto, Dolby Vision, the HDR10 / HDR10+ layer, or SDR. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun HdrOutputSection(state: PlayerState, mode: Int, onMode: (Int) -> Unit) {
    val video = state.videoFormat
    val kind = state.hdr()
    PanelHeading("HDR output")
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        HdrMode.labels.forEach { (value, name) ->
            val allowed = value != HdrMode.SDR || HdrMode.sdrSupported
            FilterChip(
                selected = mode == value,
                enabled = allowed,
                onClick = { onMode(value) },
                label = { Text(name) },
            )
        }
    }
    val detail = buildList {
        add("This video: " + (kind ?: "SDR"))
        PlayerState.dvProfile(video)?.let { add("Dolby Vision $it") }
    }.joinToString(" · ")
    Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.Accent, modifier = Modifier.padding(top = 4.dp))
    Text(
        when (mode) {
            HdrMode.DOLBY_VISION, HdrMode.AUTO -> "Dolby Vision files use the Dolby Vision decoder; HDR10 and HDR10+ files play as they are."
            HdrMode.HDR10 -> "Dolby Vision files play their HDR10 / HDR10+ layer (profile 8.1 has one; profile 5 doesn't and stays Dolby Vision). HDR10+ brightness data needs 60 fps off."
            else -> "HDR videos are tone-mapped to SDR by Android: dimmer highlights, no HDR mode on the screen."
        } + if (!HdrMode.sdrSupported) " SDR needs Android 15." else "",
        style = MaterialTheme.typography.bodySmall,
        color = Palette.TextFaint,
    )
}

@UnstableApi
@Composable
private fun VideoTab(
    state: PlayerState,
    resizeMode: Int,
    onResize: (Int) -> Unit,
    aspect: Float?,
    onAspect: (Float?) -> Unit,
    zoom: Float,
    onZoom: (Float) -> Unit,
    picture: PictureControl,
    onPictureChange: (Float, Boolean) -> Unit,
    memc: MemcControl,
    memcAvailable: Boolean,
    onMemcChange: (Boolean, Int, Int) -> Unit,
    onExport: () -> Unit,
    hdrMode: Int,
    onHdrMode: (Int) -> Unit,
    threeD: ThreeDUi?,
    sleepLeftMin: Int = 0,
    sleepAtEnd: Boolean = false,
    onSleep: (Int) -> Unit = {},
) {
    val player = state.player
    Column {
        if (threeD != null) ThreeDSection(threeD)
        HdrOutputSection(state, hdrMode, onHdrMode)

        PanelHeading("Scaling")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Crop",
                AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch",
            ).forEach { (mode, name) ->
                FilterChip(selected = resizeMode == mode, onClick = { onResize(mode) }, label = { Text(name) })
            }
        }

        PanelHeading("Aspect ratio")
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            listOf(
                null to "Original", 16f / 9f to "16:9", 4f / 3f to "4:3", 21f / 9f to "21:9",
                2.39f to "2.39:1", 1.85f to "1.85:1", 2f to "2:1",
            ).forEach { (ratio, name) ->
                FilterChip(selected = aspect == ratio, onClick = { onAspect(ratio) }, label = { Text(name) })
            }
        }
        PanelHeading("Zoom  ${(zoom * 100).roundToInt()}%")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = zoom,
                onValueChange = { onZoom((it * 20).roundToInt() / 20f) },
                valueRange = 1f..3f,
                colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onZoom(1f); onAspect(null); onResize(AspectRatioFrameLayout.RESIZE_MODE_FIT) }) {
                Text("Reset")
            }
        }
        Text(
            "Tip: pinch the video to zoom; 133% removes black bars from 2.39:1 films on a 16:9 picture.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
        )

        if (!BuildConfig.TV) {
        PanelHeading("Picture")
        var boost by remember { mutableFloatStateOf(picture.boost) }
        Text(
            "HDR boost  ${(boost * 100).roundToInt()}%",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
        )
        Slider(
            value = boost,
            onValueChange = { boost = (it * 20).roundToInt() / 20f; picture.boost = boost },
            onValueChangeFinished = { onPictureChange(boost, picture.autoHdr) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent),
        )
        var pictureStatus by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            while (true) {
                val hdrVideo = state.hdr()?.let { it != "Auto HDR" } == true
                val pipeline = when (picture.pipelineHdr) {
                    null -> "pipeline not running"
                    true -> "HDR pipeline"
                    false -> "SDR pipeline"
                }
                pictureStatus = when {
                    !memcAvailable -> "Off while 3D is on (or not available for this video)"
                    picture.fakedHdr -> "Auto HDR · SDR white at ${picture.sdrWhiteNits.roundToInt()} nits, highlights up to ${picture.sdrPeakNits.roundToInt()}"
                    hdrVideo && picture.boost > 0f -> "HDR video · brightness ×${String.format(java.util.Locale.US, "%.1f", 1f + 0.8f * picture.boost)} (soft roll-off at the top)"
                    picture.boost > 0f -> "SDR video · brighter picture and backlight raised"
                    else -> "Off"
                } + "  [$pipeline, mode ${picture.lastMode}]"
                delay(500)
            }
        }
        Text(
            pictureStatus,
            style = MaterialTheme.typography.bodySmall,
            color = if (picture.fakedHdr || picture.boost > 0f) Palette.Accent else Palette.TextDim,
        )
        Text(
            "Raises light levels while keeping each colour's hue and saturation, so it doesn't wash out, and turns the screen backlight up with it. If boost was off when the video started, the video restarts once at the same spot.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Auto HDR (experimental)", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                Text(
                    "Turns SDR videos into HDR10 so the screen runs in HDR mode. Colours were wrong on some videos in testing: switch it off if the picture looks odd. Switching restarts the video.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.TextDim,
                )
            }
            IosSwitch(checked = picture.autoHdr, onCheckedChange = { onPictureChange(boost, it) })
        }

        }
        PanelHeading(
            when {
                sleepAtEnd -> "Sleep timer  ·  end of video"
                sleepLeftMin > 0 -> "Sleep timer  ·  $sleepLeftMin min left"
                else -> "Sleep timer"
            }
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 45 to "45 min", 60 to "1 hr", -1 to "End of video").forEach { (m, label) ->
                FilterChip(
                    selected = when {
                        m < 0 -> sleepAtEnd
                        m == 0 -> !sleepAtEnd && sleepLeftMin == 0
                        else -> false
                    },
                    onClick = { onSleep(m) },
                    label = { Text(label) },
                )
            }
        }

        PanelHeading("Speed")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { sp ->
                FilterChip(
                    selected = state.speed == sp,
                    onClick = { player.setPlaybackSpeed(sp) },
                    label = { Text(if (sp == 1f) "1×" else "$sp×") },
                )
            }
        }

        PanelHeading("Now playing")
        playbackInfo(state).forEach { (k, value) ->
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(k, style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint, modifier = Modifier.width(110.dp))
                Text(value, style = MaterialTheme.typography.bodySmall, color = Color.White)
            }
        }
    }
}

/** The 60 fps (MEMC) settings: on/off, target rate, quality, export and stats. */
@Composable
private fun MotionTab(
    memc: MemcControl,
    memcAvailable: Boolean,
    onMemcChange: (Boolean, Int, Int) -> Unit,
    onExport: () -> Unit,
) {
    Column {
        PanelHeading("Smooth motion (MEMC)")
        var on by remember { mutableStateOf(memc.enabled) }
        var fps by remember { mutableIntStateOf(memc.targetFps) }
        var quality by remember { mutableIntStateOf(memc.quality) }
        var status by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            while (true) {
                status = memcStatus(memc, memcAvailable)
                delay(500)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Frame interpolation", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (memc.active && on) Palette.Accent else Palette.TextDim,
                )
            }
            IosSwitch(
                checked = on && memcAvailable,
                enabled = memcAvailable,
                onCheckedChange = {
                    on = it
                    onMemcChange(it, fps, quality)
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            listOf(60, 120).forEach { f ->
                FilterChip(
                    selected = fps == f,
                    onClick = { fps = f; onMemcChange(on, f, quality) },
                    label = { Text("$f fps") },
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            listOf(0 to "Battery saver", 1 to "Balanced", 2 to "Best", 3 to "AI (NPU)").forEach { (q, label) ->
                FilterChip(
                    selected = quality == q,
                    onClick = { quality = q; onMemcChange(on, fps, q) },
                    label = { Text(label) },
                )
            }
        }

        PanelHeading("Export")
        TextButton(onClick = onExport) {
            Text("Export this video at 60 fps", color = Palette.Accent)
        }
        Text(
            "Renders a new 60 fps copy in the background (Movies/MEMC Player). Watching it later needs no interpolation, so it plays cool.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
        )

        PanelHeading("Stats")
        val statsOn by MemcApp.graph.settings.showStats.flow.collectAsStateWithLifecycle()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show load and temperature while playing", style = MaterialTheme.typography.bodyMedium, color = Color.White, modifier = Modifier.weight(1f))
            IosSwitch(checked = statsOn, onCheckedChange = { MemcApp.graph.settings.showStats.set(it) })
        }
        Text(
            "CPU is this app's share of all cores. GPU is the time the graphics chip spends on this video " +
                "(or the whole phone's GPU load where the phone reports it). NPU is the time the AI chip spends on the motion model. " +
                "Temperature is the battery sensor.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint,
        )

    }
}

/** Top-bar 60 fps switch: amber when on. Tap toggles, long press opens its settings. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MotionPill(on: Boolean, active: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        Modifier
            .padding(horizontal = 4.dp)
            .height(36.dp)
            .tvFocusRing(RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(if (on) Palette.Accent else Color(0xCC15181D))
            .border(1.dp, if (on) Color.Transparent else Color(0x1FFFFFFF), RoundedCornerShape(18.dp))
            .combinedClickable(
                onClickLabel = if (on) "Turn 60 fps off" else "Turn 60 fps on",
                onLongClickLabel = "60 fps settings",
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Speed,
            null,
            tint = if (on) Color.Black else Color.White,
            modifier = Modifier.size(16.dp),
        )
        Text(
            "60 fps",
            color = if (on) Color.Black else Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

/** "HDR" / "Dolby Vision" tag in the style of the marks TVs show when HDR starts. */
@Composable
private fun FormatBadge(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black, letterSpacing = 1.2.sp),
        color = Palette.Accent,
        modifier = Modifier
            .background(Color(0xD10B0D10), RoundedCornerShape(6.dp))
            .border(1.dp, Color(0x73FFB547), RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

private fun statsLine(s: PerfStats.Sample, memc: MemcControl): String = listOfNotNull(
    "CPU ${s.cpuPercent}%",
    when {
        s.gpuPercent < 0 -> "GPU n/a"
        s.gpuSystemWide -> "GPU ${s.gpuPercent}%"
        else -> "GPU ${s.gpuPercent}% (video)"
    },
    when {
        !memc.enabled || memc.quality != 3 -> "NPU idle"
        s.npuMsPerPass > 0 -> "NPU ${s.npuPercent}% (${s.npuMsPerPass} ms)"
        else -> "NPU ${s.npuPercent}%"
    },
    s.temperatureC?.let { String.format(java.util.Locale.US, "%.1f°C", it) + (s.thermal?.let { t -> " $t" } ?: "") },
    // Frames the engine produced this second; above the target while it refills its buffer.
    if (s.fps > 0) "rendering ${s.fps} fps" else null,
    if (memc.bufferFrames > 0) "buffer ${memc.bufferedFrames}/${memc.bufferFrames}" else null,
    if (s.droppedTotal > 0) "${s.droppedTotal} dropped" else null,
).joinToString("  ·  ")

private fun memcStatus(memc: MemcControl, available: Boolean): String {
    val src = memc.sourceFps
    val main = when {
        !available -> return "Not available for this video (the video pipeline refused it)"
        !memc.enabled -> return "Off"
        memc.thermalLevel >= 4 -> "Paused: the phone is very hot. It resumes by itself when it cools"
        memc.easeLevel >= 4 -> "Paused: the phone couldn't keep up at this resolution"
        memc.active -> String.format(java.util.Locale.US, "Interpolating %.3f → %d fps", src, memc.effectiveFps())
        src > 0f && src >= memc.targetFps * 0.8f ->
            String.format(java.util.Locale.US, "Video is already %.0f fps - nothing to add", src)
        else -> "Starting… (measuring the video's frame rate)"
    }
    val size = if (memc.procWidth > 0) " · ${memc.procWidth}×${memc.procHeight}, ${memc.bufferFrames}-frame buffer" else ""
    val heat = if (memc.thermalLevel == 3) " · lightest mode while the phone is hot" else ""
    val eased = if (memc.easeLevel in 1..3) " · eased ${memc.easeLevel}/3 to stay smooth" else ""
    val ai = if (memc.quality == 3 && memc.npuStatus.isNotBlank()) "\n${memc.npuStatus}" else ""
    return main + size + eased + heat + ai
}

@UnstableApi
private fun playbackInfo(state: PlayerState): List<Pair<String, String>> {
    val v = state.videoFormat
    val a = state.audioFormat
    val vd = state.videoDecoder
    val ad = state.audioDecoder
    return buildList {
        if (v != null) {
            add("Video" to listOfNotNull(
                PlayerState.codecName(v.sampleMimeType),
                if (v.width > 0) "${v.width}×${v.height}" else null,
                if (v.frameRate > 0) String.format(java.util.Locale.US, "%.3f fps", v.frameRate) else null,
            ).joinToString(" · "))
            add("HDR" to (state.hdr() ?: "SDR"))
            PlayerState.dvProfile(v)?.let { add("Dolby Vision" to it) }
        }
        if (vd != null) {
            val hw = vd.startsWith("c2.qti") || vd.startsWith("OMX.qcom") || vd.startsWith("c2.exynos") || vd.contains("hw", true)
            add("Video decoder" to vd + if (hw) "  (hardware)" else "")
        }
        if (a != null) {
            add("Audio" to listOfNotNull(
                PlayerState.codecName(a.sampleMimeType),
                PlayerState.channels(a.channelCount),
                if (a.sampleRate > 0) "${a.sampleRate / 1000.0} kHz" else null,
            ).joinToString(" · "))
        }
        if (ad != null) add("Audio decoder" to ad)
        add("Buffered" to "${((state.buffered - state.position).coerceAtLeast(0) / 1000)} s ahead")
    }
}

@Composable
private fun TrackRow(title: String, detail: String?, selected: Boolean, supported: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = supported, onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp)) {
            if (selected) Icon(Icons.Filled.Check, null, tint = Palette.Accent)
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (supported) Color.White else Palette.TextFaint,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    detail + if (!supported) " · not supported" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.TextDim,
                )
            }
        }
    }
}

package com.jainz.memc.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput

/**
 * Subtitle timing. A positive delay shows subtitles later, a negative one earlier.
 * Read on the playback thread, set from the player controls.
 */
object SubtitleSync {
    @Volatile var delayUs: Long = 0L
}

/** The usual renderers, with each subtitle renderer shifted by [SubtitleSync.delayUs]. */
@UnstableApi
class SyncedRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val start = out.size
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
        for (i in start until out.size) out[i] = DelayedTextRenderer(out[i])
    }
}

/** Draws the subtitles of a moment earlier or later than the picture. */
@UnstableApi
private class DelayedTextRenderer(private val inner: Renderer) : Renderer by inner {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        inner.render(positionUs - SubtitleSync.delayUs, elapsedRealtimeUs)
    }
}

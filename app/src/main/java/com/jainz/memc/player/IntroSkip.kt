package com.jainz.memc.player

import android.content.Context

/**
 * How long each show's opening is. Starts at a typical length and learns from the viewer:
 * if they move back or forward right after skipping, the next episode skips by that much less or more.
 */
class IntroSkip(context: Context) {
    private val prefs = context.getSharedPreferences("intro_skip", Context.MODE_PRIVATE)

    fun lengthMs(showId: Long): Long = prefs.getLong(showId.toString(), DEFAULT_MS)

    fun adjust(showId: Long, byMs: Long) {
        val next = (lengthMs(showId) + byMs).coerceIn(MIN_MS, MAX_MS)
        prefs.edit().putLong(showId.toString(), next).apply()
    }

    companion object {
        const val DEFAULT_MS = 85_000L
        const val MIN_MS = 20_000L
        const val MAX_MS = 180_000L
        /** The button shows in the first minutes of an episode only. */
        const val WINDOW_MS = 6 * 60_000L
        /** A seek this soon after skipping counts as fixing the skip. */
        const val LEARN_MS = 20_000L
    }
}

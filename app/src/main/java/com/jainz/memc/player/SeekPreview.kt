package com.jainz.memc.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Small pictures for the seek bar, taken straight from the video file. Works for files on the
 * phone and on the media server; files on network shares (smb://) have no preview.
 */
class SeekPreview(private val context: Context) {
    private val busy = Mutex()
    private var retriever: MediaMetadataRetriever? = null
    private var openUri: String? = null
    private var failedUri: String? = null

    /** The picture near [positionMs], or null when it can't be read (or another read is running). */
    suspend fun frameAt(uri: Uri?, positionMs: Long): Bitmap? {
        if (uri == null) return null
        val key = uri.toString()
        if (key == failedUri) return null
        if (uri.scheme !in setOf("content", "file", "http", "https")) return null
        if (!busy.tryLock()) return null
        return try {
            withContext(Dispatchers.IO) {
                val r = open(uri, key) ?: return@withContext null
                runCatching {
                    val us = positionMs.coerceAtLeast(0L) * 1000L
                    if (Build.VERSION.SDK_INT >= 27) {
                        r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, HEIGHT)
                    } else {
                        r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { scale(it) }
                    }
                }.getOrNull()
            }
        } finally {
            busy.unlock()
        }
    }

    private fun open(uri: Uri, key: String): MediaMetadataRetriever? {
        if (key == openUri) return retriever
        release()
        val r = MediaMetadataRetriever()
        return try {
            when (uri.scheme) {
                "http", "https" -> r.setDataSource(key, emptyMap())
                else -> r.setDataSource(context, uri)
            }
            retriever = r
            openUri = key
            r
        } catch (e: Exception) {
            runCatching { r.release() }
            failedUri = key
            null
        }
    }

    private fun scale(b: Bitmap): Bitmap {
        val ratio = minOf(WIDTH.toFloat() / b.width, HEIGHT.toFloat() / b.height, 1f)
        if (ratio >= 1f) return b
        return Bitmap.createScaledBitmap(b, (b.width * ratio).toInt().coerceAtLeast(1), (b.height * ratio).toInt().coerceAtLeast(1), true)
    }

    fun release() {
        runCatching { retriever?.release() }
        retriever = null
        openUri = null
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 180
    }
}

package com.vortexae.editor.media

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.vortexae.engine.EngineNative
import java.io.File
import java.io.FileOutputStream

/**
 * RAM preview + proxy frame cache for heavy multi-layer playback.
 *
 * Decoded frames are cached as downscaled bitmaps (proxy resolution chosen
 * by the C++ engine from layer count + safe-mode cap) in an LRU sized from
 * device RAM. Scrubbing back over cached time is then instant instead of
 * re-decoding. Proxy frames also persist to Cache/proxies on disk.
 */
class RamPreviewCache(context: Context, safeMode: Boolean) {

    private val appContext = context.applicationContext
    private val proxyDir = File(
        appContext.getExternalFilesDir(null) ?: appContext.filesDir,
        "Documents/VortexAE/Cache/proxies",
    ).apply { mkdirs() }

    private val budgetBytes: Int = run {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val total = memInfo.totalMem
        val budget = if (safeMode) total / 16 else total / 8
        budget.coerceIn(64L * 1024 * 1024, 512L * 1024 * 1024).toInt()
    }

    private val cache = object : LruCache<String, Bitmap>(budgetBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    val budgetMb: Int get() = budgetBytes / (1024 * 1024)
    val cachedFrames: Int get() = cache.snapshot().size

    /** Proxy long-edge for this layer count under the safe-mode cap. */
    fun proxyEdge(sourceLongEdge: Int, layerCount: Int, safeModeCap: Int): Int =
        EngineNative.proxyLongEdge(sourceLongEdge, layerCount, safeModeCap)

    /**
     * Frame bitmap for [clipId] at [timeSec] (bucketed to 0.25s), from RAM,
     * disk proxy, or a fresh retriever decode at proxy resolution.
     * Call off the main thread.
     */
    fun frame(
        clipId: String,
        uri: Uri,
        timeSec: Float,
        proxyLongEdge: Int,
    ): Bitmap? {
        val bucket = (timeSec * 4).toInt()
        val key = "$clipId@$bucket/${proxyLongEdge}"
        cache.get(key)?.let { return it }

        val diskFile = File(proxyDir, key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".jpg")
        if (diskFile.isFile) {
            android.graphics.BitmapFactory.decodeFile(diskFile.absolutePath)?.let {
                cache.put(key, it)
                return it
            }
        }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val raw = retriever.getFrameAtTime(
                (timeSec * 1_000_000).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            ) ?: return null
            val scaled = scaleToLongEdge(raw, proxyLongEdge)
            if (scaled !== raw) raw.recycle()
            cache.put(key, scaled)
            runCatching {
                FileOutputStream(diskFile).use {
                    scaled.compress(Bitmap.CompressFormat.JPEG, 80, it)
                }
            }
            scaled
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun clear() {
        cache.evictAll()
    }

    private fun scaleToLongEdge(bitmap: Bitmap, longEdge: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= longEdge) return bitmap
        val ratio = longEdge.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }
}

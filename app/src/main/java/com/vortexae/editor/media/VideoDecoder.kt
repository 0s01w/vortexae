package com.vortexae.editor.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Hardware video decode (MediaCodec) into a SurfaceTexture surface.
 * A pump thread feeds the decoder and releases frames to the surface,
 * paced against a simple playback clock. Seeks flush and re-sync.
 * Used for preview; export uses [ExportDecoder] (frame-accurate, no pacing).
 */
class VideoDecoder(
    private val context: Context,
    private val uri: Uri,
    private val surface: Surface,
) {
    @Volatile var playing: Boolean = false
    @Volatile private var released = false
    @Volatile private var seekRequestUs: Long = -1L
    @Volatile var videoWidth: Int = 0; private set
    @Volatile var videoHeight: Int = 0; private set
    @Volatile var durationUs: Long = 0; private set

    private var worker: Thread? = null

    @Volatile var rotationDegrees: Int = 0; private set

    fun start(startAtSec: Float) {
        if (worker?.isAlive == true) return
        released = false
        seekRequestUs = (startAtSec * 1_000_000).toLong().coerceAtLeast(0)
        worker = thread(name = "VortexAE-Decoder", isDaemon = true) { pump() }
    }

    fun seekTo(sec: Float) {
        seekRequestUs = (sec * 1_000_000).toLong().coerceAtLeast(0)
    }

    fun release() {
        released = true
        playing = false
        val thread = worker
        worker = null
        thread?.interrupt()
        // Join so the caller can safely release the Surface/SurfaceTexture:
        // rendering into a released surface crashes on several OEM codecs.
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(600) }
        }
    }

    private fun pump() {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            extractor = MediaExtractor()
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                Log.w(TAG, "No video track in $uri")
                return
            }
            extractor.selectTrack(trackIndex)
            videoWidth = if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                format.getInteger(MediaFormat.KEY_WIDTH)
            } else 0
            videoHeight = if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                format.getInteger(MediaFormat.KEY_HEIGHT)
            } else 0
            rotationDegrees = if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                format.getInteger(MediaFormat.KEY_ROTATION)
            } else 0
            durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, surface, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var clockStartNs = System.nanoTime()
            var clockBaseUs = 0L
            var firstFrame = true

            while (!released) {
                val seekUs = seekRequestUs
                if (seekUs >= 0) {
                    seekRequestUs = -1
                    codec.flush()
                    extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    inputDone = false
                    clockBaseUs = seekUs
                    clockStartNs = System.nanoTime()
                    firstFrame = true
                }

                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(5_000)
                    if (inIndex >= 0) {
                        val buffer: ByteBuffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inIndex, 0, size, extractor.sampleTime, 0,
                            )
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 5_000)
                if (outIndex >= 0) {
                    val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (playing && !firstFrame && !isEos) {
                        // Drop frames when >250ms behind the clock instead
                        // of accumulating lag forever (preview desync).
                        val targetNs = clockStartNs +
                            (info.presentationTimeUs - clockBaseUs) * 1_000L
                        if (System.nanoTime() - targetNs > 250_000_000L) {
                            codec.releaseOutputBuffer(outIndex, false)
                            continue
                        }
                    }
                    if (playing && !firstFrame) {
                        // Pace against the playback clock.
                        val targetNs = clockStartNs +
                            (info.presentationTimeUs - clockBaseUs) * 1_000L
                        val sleepNs = targetNs - System.nanoTime()
                        if (sleepNs > 0) {
                            try {
                                Thread.sleep(sleepNs / 1_000_000, (sleepNs % 1_000_000).toInt())
                            } catch (_: InterruptedException) {
                                if (released) break
                            }
                        }
                    }
                    if (!playing && !firstFrame) {
                        // Paused: hold this frame until play or seek.
                        while (!playing && !released && seekRequestUs < 0) {
                            Thread.sleep(30)
                        }
                        clockStartNs = System.nanoTime()
                        clockBaseUs = info.presentationTimeUs
                    }
                    codec.releaseOutputBuffer(outIndex, true)
                    firstFrame = false
                    if (isEos) {
                        playing = false
                        // Hold last frame; wait for a seek.
                        while (!released && seekRequestUs < 0) Thread.sleep(50)
                    }
                }
            }
        } catch (e: Exception) {
            if (!released) Log.e(TAG, "Decoder failed for $uri", e)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    companion object { private const val TAG = "VideoDecoder" }
}

/**
 * Frame-accurate synchronous decoder for export: advance to a target
 * presentation time, rendering into the SurfaceTexture surface.
 */
class ExportDecoder(
    private val context: Context,
    private val uri: Uri,
    private val surface: Surface,
) {
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var inputDone = false
    private var outputDone = false
    var videoWidth: Int = 0; private set
    var videoHeight: Int = 0; private set
    var rotationDegrees: Int = 0; private set

    fun open(): Boolean {
        return try {
            val ex = MediaExtractor()
            ex.setDataSource(context, uri, null)
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    ex.selectTrack(i)
                    format = f
                    break
                }
            }
            if (format == null) {
                ex.release()
                return false
            }
            videoWidth = if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                format.getInteger(MediaFormat.KEY_WIDTH)
            } else 0
            videoHeight = if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                format.getInteger(MediaFormat.KEY_HEIGHT)
            } else 0
            rotationDegrees = if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                format.getInteger(MediaFormat.KEY_ROTATION)
            } else 0
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            c.configure(format, surface, null, 0)
            c.start()
            extractor = ex
            codec = c
            true
        } catch (e: Exception) {
            Log.e(TAG, "ExportDecoder open failed", e)
            false
        }
    }

    fun seekTo(sec: Float) {
        val ex = extractor ?: return
        val c = codec ?: return
        c.flush()
        ex.seekTo((sec * 1_000_000).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        inputDone = false
        outputDone = false
    }

    /**
     * Decode forward until a frame with pts >= [targetUs] is rendered to the
     * surface. Returns true when a frame was rendered.
     */
    fun advanceTo(targetUs: Long): Boolean {
        val ex = extractor ?: return false
        val c = codec ?: return false
        if (outputDone) return false
        val info = MediaCodec.BufferInfo()
        var rendered = false
        var guard = 0
        var stalledRounds = 0
        while (guard++ < 600) {
            if (!inputDone) {
                val inIndex = c.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    val buffer = c.getInputBuffer(inIndex)!!
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) {
                        c.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        c.queueInputBuffer(inIndex, 0, size, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val outIndex = c.dequeueOutputBuffer(info, 10_000)
            if (outIndex < 0) {
                // Codec stall: bail out instead of hanging the export.
                if (++stalledRounds > 200) break
                continue
            }
            stalledRounds = 0
            if (outIndex >= 0) {
                val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val render = info.presentationTimeUs >= targetUs || isEos
                c.releaseOutputBuffer(outIndex, render)
                if (render && info.size > 0) rendered = true
                if (isEos) {
                    outputDone = true
                    break
                }
                if (info.presentationTimeUs >= targetUs) break
            }
        }
        return rendered
    }

    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor?.release() }
        codec = null
        extractor = null
    }

    companion object { private const val TAG = "ExportDecoder" }
}

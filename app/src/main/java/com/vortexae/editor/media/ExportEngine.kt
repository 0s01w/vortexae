package com.vortexae.editor.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import com.vortexae.engine.EngineNative
import com.vortexae.editor.model.AnimationMath
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.AnimatedTransform
import com.vortexae.editor.model.CompGraph
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.MatteType
import com.vortexae.editor.model.Light3D
import com.vortexae.editor.model.LightType
import com.vortexae.editor.model.PuppetWarp
import com.vortexae.editor.model.Scene3D
import com.vortexae.editor.model.TransformResolver
import com.vortexae.editor.model.ViewMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class ExportSettings(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val outputFile: File,
) {
    companion object {
        /** Render at target resolution (never upscale a 1080p intermediate). */
        fun forResolution(
            label: String,
            project: EditorProject,
            outputDir: File,
        ): ExportSettings {
            val (w, h, bitrate) = when (label) {
                "4K" -> Triple(3840, 2160, 45_000_000)
                "2K" -> Triple(2560, 1440, 24_000_000)
                else -> Triple(1920, 1080, 16_000_000)
            }
            // Keep the project aspect: scale the long edge to the target class.
            val presetAspect = project.preset.width.toFloat() / project.preset.height
            val targetLong = maxOf(w, h)
            val outW: Int
            val outH: Int
            val rawW: Int
            val rawH: Int
            if (presetAspect >= 1f) {
                rawW = targetLong
                rawH = (targetLong / presetAspect).toInt()
            } else {
                rawH = targetLong
                rawW = (targetLong * presetAspect).toInt()
            }
            // 16-align: MediaTek/Mali encoders reject/crop sizes like
            // 1080 (not a multiple of 16), incl. vertical 1080x1920.
            val (alignedW, alignedH) = ExportMath.alignedSize(rawW, rawH)
            outW = alignedW
            outH = alignedH
            val safeName = project.name.replace(Regex("[^A-Za-z0-9_-]"), "_")
            return ExportSettings(
                width = outW, height = outH,
                fps = ExportMath.safeFps(project.preset.fps),
                bitrate = bitrate,
                outputFile = File(outputDir, "${safeName}_${label}.mp4"),
            )
        }
    }
}

enum class ExportPhase { IDLE, RUNNING, PAUSED, COOLING, DONE, FAILED, CANCELLED }

/** Shared export state the UI observes (service writes, UI reads). */
object ExportState {
    @Volatile var phase: ExportPhase = ExportPhase.IDLE
    @Volatile var progress: Float = 0f
    @Volatile var message: String = ""
    @Volatile var outputPath: String? = null
}

/**
 * Hardware export: timeline frames are composited with OpenGL ES directly
 * at the target resolution into a MediaCodec encoder surface, muxed to MP4.
 * Work is split into passes (C++ engine decides pass length from thermal
 * status + safe mode); between passes the engine checkpoints, honors
 * pause/cancel, and cools down when the device is thermally severe.
 *
 * Audio: timeline audio/video-clip audio is decoded, mixed sample-accurate
 * against the video clock, AAC-encoded and muxed interleaved by PTS.
 */
class ExportEngine(
    private val context: Context,
    private val project: EditorProject,
    private val settings: ExportSettings,
    private val safeMode: Boolean,
    private val audioFrames: Map<String, List<AudioDsp.BandFrame>> = emptyMap(),
    private val onProgress: (Float, ExportPhase, String) -> Unit,
) {
    private var activeCompositor: GlCompositor? = null
    private val maskTextures = HashMap<Int, Int>()
    private val meshCache = HashMap<String, ModelLoader.Mesh?>()
    private val resolver = TransformResolver(project, audioFrames)
    @Volatile var paused: Boolean = false
    @Volatile var cancelled: Boolean = false

    fun run(): Boolean {
        ExportState.phase = ExportPhase.RUNNING
        var egl: EglCore? = null
        var encoder: MediaCodec? = null
        var audioEncoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var compositor: GlCompositor? = null
        var success = false
        val decoders = HashMap<String, ExportDecoder>()
        val surfaceTextures = HashMap<String, SurfaceTexture>()
        val oesTextures = HashMap<String, Int>()
        val imageTextures = HashMap<String, Int>()
        try {
            val parent = settings.outputFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw IllegalStateException(
                    "Export folder bana nahi saka: ${parent.absolutePath}"
                )
            }
            // Free-space precheck (storage edge case: full disk mid-export
            // otherwise leaves a corrupt MP4 with no explanation).
            val needed = ExportMath.estimatedBytes(
                project.durationSec, settings.bitrate,
            )
            val usable = parent?.usableSpace ?: Long.MAX_VALUE
            if (usable in 1 until needed) {
                throw IllegalStateException(
                    "Storage kam hai: export ke liye lagbhag " +
                        "${needed / 1_000_000} MB chahiye, " +
                        "${usable / 1_000_000} MB free hai"
                )
            }
            if (settings.outputFile.exists()) settings.outputFile.delete()

            // --- Audio mix (sample-accurate against the video clock) ---
            val audioMix = prepareAudioMix()
            val audioSampleRate = 44_100
            if (audioMix != null && audioMix.isNotEmpty()) {
                val audioFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, audioSampleRate, 1,
                ).apply {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                audioEncoder = MediaCodec.createEncoderByType(
                    MediaFormat.MIMETYPE_AUDIO_AAC
                )
                audioEncoder.configure(
                    audioFormat, null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE,
                )
                audioEncoder.start()
            }

            // --- Video encoder with resolution fallback ---
            var encodeWidth = settings.width
            var encodeHeight = settings.height
            var encoderSurface: Surface? = null
            val attempts = listOf(
                settings.width to settings.height,
                ExportMath.alignedSize(1920, 1080 * settings.height /
                    maxOf(settings.width, 1)),
                ExportMath.alignedSize(1280, 720 * settings.height /
                    maxOf(settings.width, 1)),
            ).distinct()
            var lastError: Exception? = null
            for ((attemptW, attemptH) in attempts) {
                try {
                    val format = MediaFormat.createVideoFormat(
                        MediaFormat.MIMETYPE_VIDEO_AVC, attemptW, attemptH,
                    ).apply {
                        setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, settings.bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, settings.fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                        if (android.os.Build.VERSION.SDK_INT >= 23) {
                            setInteger(
                                MediaFormat.KEY_PROFILE,
                                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                            )
                            setInteger(
                                MediaFormat.KEY_LEVEL,
                                avcLevelConstant(attemptW, attemptH, settings.fps),
                            )
                        }
                    }
                    val candidate = MediaCodec.createEncoderByType(
                        MediaFormat.MIMETYPE_VIDEO_AVC
                    )
                    candidate.configure(
                        format, null, null,
                        MediaCodec.CONFIGURE_FLAG_ENCODE,
                    )
                    encoderSurface = candidate.createInputSurface()
                    candidate.start()
                    encoder = candidate
                    encodeWidth = attemptW
                    encodeHeight = attemptH
                    lastError = null
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "Encoder ${attemptW}x$attemptH failed", e)
                    lastError = e
                }
            }
            val videoEncoder = encoder
                ?: throw IllegalStateException(
                    "Video encoder start nahi hua: ${lastError?.message}"
                )
            if (encodeWidth != settings.width ||
                encodeHeight != settings.height
            ) {
                ExportState.message =
                    "Encoder ne ${settings.width}x${settings.height} reject " +
                        "kiya, ${encodeWidth}x$encodeHeight par export ho raha hai"
            }

            egl = EglCore(encoderSurface!!)
            egl.makeCurrent()
            compositor = GlCompositor(context).apply { init() }
            activeCompositor = compositor

            muxer = MediaMuxer(
                settings.outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            var muxerStarted = false
            var videoTrack = -1
            var audioTrack = -1
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null
            val bufferInfo = MediaCodec.BufferInfo()

            // Encoded samples queue until both tracks exist, then audio is
            // written interleaved by PTS ahead of each video sample.
            class QueuedSample(
                val bytes: ByteArray,
                val ptsUs: Long,
                val flags: Int,
            )
            val pendingAudio = ArrayDeque<QueuedSample>()
            val pendingVideo = ArrayDeque<QueuedSample>()

            fun writeQueued(track: Int, sample: QueuedSample) {
                val buffer = java.nio.ByteBuffer.wrap(sample.bytes)
                val info = MediaCodec.BufferInfo().apply {
                    set(0, sample.bytes.size, sample.ptsUs, sample.flags)
                }
                muxer.writeSampleData(track, buffer, info)
            }
            fun flushAudioUpTo(ptsUs: Long) {
                while (pendingAudio.isNotEmpty() &&
                    pendingAudio.first().ptsUs <= ptsUs
                ) {
                    writeQueued(audioTrack, pendingAudio.removeFirst())
                }
            }
            fun tryStartMuxer() {
                if (muxerStarted || videoFormat == null) return
                if (audioEncoder != null && audioFormat == null) return
                videoTrack = muxer.addTrack(videoFormat!!)
                if (audioFormat != null) {
                    audioTrack = muxer.addTrack(audioFormat!!)
                }
                muxer.start()
                muxerStarted = true
                while (pendingVideo.isNotEmpty()) {
                    val sample = pendingVideo.removeFirst()
                    flushAudioUpTo(sample.ptsUs)
                    writeQueued(videoTrack, sample)
                }
            }
            fun handleVideoSample(buffer: java.nio.ByteBuffer?, info: MediaCodec.BufferInfo) {
                if (buffer == null || info.size <= 0) return
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    return
                }
                val bytes = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                buffer.get(bytes)
                val sample = QueuedSample(
                    bytes, info.presentationTimeUs, info.flags,
                )
                if (!muxerStarted) {
                    pendingVideo.addLast(sample)
                } else {
                    flushAudioUpTo(sample.ptsUs)
                    writeQueued(videoTrack, sample)
                }
            }
            fun drainVideo(endOfStream: Boolean) {
                if (endOfStream) videoEncoder.signalEndOfInputStream()
                val deadline = System.currentTimeMillis() + 10_000
                while (true) {
                    val index = videoEncoder.dequeueOutputBuffer(
                        bufferInfo, 10_000,
                    )
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                            if (System.currentTimeMillis() > deadline) {
                                Log.w(TAG, "Video encoder EOS timeout")
                                return
                            }
                        }
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            videoFormat = videoEncoder.outputFormat
                            tryStartMuxer()
                        }
                        index >= 0 -> {
                            handleVideoSample(
                                videoEncoder.getOutputBuffer(index),
                                bufferInfo,
                            )
                            val eos = bufferInfo.flags and
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            videoEncoder.releaseOutputBuffer(index, false)
                            if (eos) return
                        }
                    }
                }
            }

            var audioFedSamples = 0
            var audioInputDone = audioEncoder == null
            fun drainAudio(endOfStream: Boolean) {
                val codec = audioEncoder ?: return
                val deadline = System.currentTimeMillis() + 10_000
                while (true) {
                    val index = codec.dequeueOutputBuffer(bufferInfo, 5_000)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                            if (System.currentTimeMillis() > deadline) return
                        }
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            audioFormat = codec.outputFormat
                            tryStartMuxer()
                        }
                        index >= 0 -> {
                            val buffer = codec.getOutputBuffer(index)
                            if (buffer != null && bufferInfo.size > 0 &&
                                bufferInfo.flags and
                                MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                            ) {
                                val bytes = ByteArray(bufferInfo.size)
                                buffer.position(bufferInfo.offset)
                                buffer.limit(
                                    bufferInfo.offset + bufferInfo.size
                                )
                                buffer.get(bytes)
                                pendingAudio.addLast(
                                    QueuedSample(
                                        bytes,
                                        bufferInfo.presentationTimeUs,
                                        bufferInfo.flags,
                                    )
                                )
                                tryStartMuxer()
                            }
                            val eos = bufferInfo.flags and
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(index, false)
                            if (eos) return
                        }
                    }
                }
            }
            fun feedAudio(upToSample: Int) {
                val codec = audioEncoder ?: return
                val mix = audioMix ?: return
                while (!audioInputDone && audioFedSamples < upToSample) {
                    val index = codec.dequeueInputBuffer(5_000)
                    if (index < 0) {
                        drainAudio(false)
                        return
                    }
                    val buffer = codec.getInputBuffer(index)
                    if (buffer == null) {
                        codec.queueInputBuffer(index, 0, 0, 0, 0)
                        continue
                    }
                    buffer.clear()
                    val capacitySamples = buffer.remaining() / 2
                    val chunk = minOf(
                        capacitySamples, 1024,
                        upToSample - audioFedSamples,
                        mix.size - audioFedSamples,
                    )
                    if (chunk <= 0) {
                        if (audioFedSamples >= mix.size) {
                            codec.queueInputBuffer(
                                index, 0, 0,
                                ExportMath.audioPtsUs(
                                    audioFedSamples.toLong(), audioSampleRate,
                                ),
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            audioInputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, 0, 0, 0)
                        }
                        break
                    }
                    val shorts = buffer.order(
                        java.nio.ByteOrder.nativeOrder()
                    ).asShortBuffer()
                    for (i in 0 until chunk) {
                        val value = mix[audioFedSamples + i]
                            .coerceIn(-1f, 1f)
                        shorts.put((value * 32767f).toInt().toShort())
                    }
                    codec.queueInputBuffer(
                        index, 0, chunk * 2,
                        ExportMath.audioPtsUs(
                            audioFedSamples.toLong(), audioSampleRate,
                        ),
                        0,
                    )
                    audioFedSamples += chunk
                    drainAudio(false)
                }
            }

            val lutStore = LutStore(
                java.io.File(
                    context.getExternalFilesDir(null) ?: context.filesDir,
                    "Documents/VortexAE/LUTs",
                )
            )
            val shaderStore = ShaderStore(
                java.io.File(
                    context.getExternalFilesDir(null) ?: context.filesDir,
                    "Documents/VortexAE/Shaders",
                )
            )
            val lutCache = HashMap<String, CubeLut?>()
            val shaderCache = HashMap<String, String?>()
            val totalFrames = kotlin.math.round(
                project.durationSec * settings.fps
            ).toInt().coerceAtLeast(1)
            val powerManager =
                context.getSystemService(Context.POWER_SERVICE) as PowerManager
            var frame = 0
            var lastProgressAt = 0L
            while (frame < totalFrames) {
                if (cancelled) {
                    ExportState.phase = ExportPhase.CANCELLED
                    return false
                }
                while (paused && !cancelled) {
                    ExportState.phase = ExportPhase.PAUSED
                    onProgress(
                        frame.toFloat() / totalFrames,
                        ExportPhase.PAUSED, "Paused",
                    )
                    Thread.sleep(200)
                }
                if (cancelled) {
                    ExportState.phase = ExportPhase.CANCELLED
                    return false
                }
                ExportState.phase = ExportPhase.RUNNING

                val thermal = if (android.os.Build.VERSION.SDK_INT >= 29) {
                    powerManager.currentThermalStatus
                } else 0
                val passFrames = EngineNative.exportPassFrames(
                    settings.fps, thermal, safeMode,
                )
                val passEnd = minOf(totalFrames, frame + passFrames)

                while (frame < passEnd) {
                    if (cancelled) break
                    val timeSec = frame.toFloat() / settings.fps
                    val layers = buildLayers(
                        timeSec, decoders, surfaceTextures, oesTextures,
                        imageTextures,
                    )
                    val flatForEffects = when (
                        val r = CompGraph.flatten(project, timeSec)
                    ) {
                        is CompGraph.FlattenResult.Ok -> r.layers
                        is CompGraph.FlattenResult.Cycle -> emptyList()
                    }
                    val effects = ResolvedEffect.resolve(
                        flatForEffects.flatMap { it.clip.effects },
                        lutProvider = { name ->
                            lutCache.getOrPut(name) { lutStore.load(name) }
                        },
                        shaderProvider = { name ->
                            shaderCache.getOrPut(name) {
                                shaderStore.loadCode(name)
                            }
                        },
                    )
                    compositor.draw(
                        encodeWidth, encodeHeight,
                        project.preset.backgroundColorArgb, layers,
                        effects = effects,
                        timeSec = timeSec,
                    )
                    egl.setPresentationTime(
                        ExportMath.framePtsUs(frame, settings.fps) * 1_000L
                    )
                    egl.swapBuffers()
                    // Feed audio up to this frame's end time: same clock.
                    if (audioMix != null) {
                        val audioUpTo = ((frame + 1).toLong() *
                            audioSampleRate / settings.fps).toInt()
                            .coerceAtMost(audioMix.size)
                        feedAudio(audioUpTo)
                    }
                    drainVideo(false)
                    frame++
                    val now = System.currentTimeMillis()
                    if (now - lastProgressAt > 250) {
                        lastProgressAt = now
                        val progress = frame.toFloat() / totalFrames
                        ExportState.progress = progress
                        onProgress(progress, ExportPhase.RUNNING, "Rendering")
                    }
                }

                if (frame < totalFrames && thermal >= 4 && !cancelled) {
                    ExportState.phase = ExportPhase.COOLING
                    onProgress(
                        frame.toFloat() / totalFrames, ExportPhase.COOLING,
                        "Cooling down (thermal)…",
                    )
                    var waited = 0
                    while (waited < 30 && !cancelled &&
                        android.os.Build.VERSION.SDK_INT >= 29 &&
                        powerManager.currentThermalStatus >= 4
                    ) {
                        Thread.sleep(1000)
                        waited++
                    }
                }
            }
            if (cancelled) {
                ExportState.phase = ExportPhase.CANCELLED
                return false
            }

            if (audioMix != null) {
                feedAudio(audioMix.size)
                if (!audioInputDone && audioEncoder != null) {
                    // Flush remaining input EOS.
                    var guard = 0
                    while (!audioInputDone && guard++ < 100) {
                        val index = audioEncoder.dequeueInputBuffer(5_000)
                        if (index >= 0) {
                            audioEncoder.queueInputBuffer(
                                index, 0, 0,
                                ExportMath.audioPtsUs(
                                    audioFedSamples.toLong(),
                                    audioSampleRate,
                                ),
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            audioInputDone = true
                        }
                        drainAudio(false)
                    }
                }
                drainAudio(true)
            }
            drainVideo(true)
            tryStartMuxer()
            if (!muxerStarted) {
                throw IllegalStateException(
                    "Muxer start nahi hua (encoder format nahi mila)"
                )
            }
            while (pendingAudio.isNotEmpty()) {
                writeQueued(audioTrack, pendingAudio.removeFirst())
            }
            muxer.stop()
            success = true
            ExportState.phase = ExportPhase.DONE
            ExportState.progress = 1f
            ExportState.outputPath = settings.outputFile.absolutePath
            onProgress(1f, ExportPhase.DONE, "Export complete")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Export failed", e)
            ExportState.phase = ExportPhase.FAILED
            ExportState.message = e.message ?: "Export failed"
            onProgress(
                ExportState.progress, ExportPhase.FAILED, ExportState.message,
            )
            return false
        } finally {
            decoders.values.forEach { it.release() }
            surfaceTextures.values.forEach { it.release() }
            if (imageTextures.isNotEmpty()) {
                runCatching {
                    GLES30.glDeleteTextures(
                        imageTextures.size,
                        imageTextures.values.toIntArray(), 0,
                    )
                }
            }
            if (maskTextures.isNotEmpty()) {
                runCatching {
                    GLES30.glDeleteTextures(
                        maskTextures.size,
                        maskTextures.values.toIntArray(), 0,
                    )
                }
            }
            compositor?.release()
            activeCompositor = null
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
            runCatching { muxer?.release() }
            egl?.release()
            if (!success && settings.outputFile.exists()) {
                // Never leave a corrupt partial MP4 behind.
                settings.outputFile.delete()
            }
        }
    }

    /** Decode + mix timeline audio; null when the timeline is silent. */
    private fun prepareAudioMix(): FloatArray? {
        val segments = ArrayList<ExportMath.AudioSegment>()
        val allClips = project.clips +
            project.compositions.flatMap { it.clips }
        val audioClips = allClips.filter {
            (it.kind == LayerKind.AUDIO || it.kind == LayerKind.VIDEO) &&
                it.uri != null && it.volume > 0f
        }
        for (clip in audioClips) {
            val pcm = AudioAnalyzer.decodePcm(
                context, Uri.parse(clip.uri),
                maxSeconds = (clip.sourceStartSec + clip.durationSec + 2)
                    .toInt().coerceIn(1, 3600),
            ) ?: continue
            if (pcm.samples.isEmpty()) continue
            segments.add(
                ExportMath.AudioSegment(
                    samples = pcm.samples,
                    sampleRate = pcm.sampleRate,
                    startSec = clip.startSec,
                    sourceStartSec = clip.sourceStartSec,
                    durationSec = clip.durationSec,
                    volume = clip.volume,
                )
            )
        }
        if (segments.isEmpty()) return null
        val mix = ExportMath.mixAudio(segments, project.durationSec)
        return if (mix.any { it != 0f }) mix else null
    }

    private fun avcLevelConstant(width: Int, height: Int, fps: Int): Int =
        when (ExportMath.h264Level(width, height, fps)) {
            4.0 -> MediaCodecInfo.CodecProfileLevel.AVCLevel4
            4.2 -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
            5.0 -> MediaCodecInfo.CodecProfileLevel.AVCLevel5
            5.1 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
            else -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
        }

    private fun buildLayers(
        timeSec: Float,
        decoders: HashMap<String, ExportDecoder>,
        surfaceTextures: HashMap<String, SurfaceTexture>,
        oesTextures: HashMap<String, Int>,
        imageTextures: HashMap<String, Int>,
    ): List<LayerDraw> {
        val canvasAspect = settings.width.toFloat() / settings.height
        val flatLayers = when (val r = CompGraph.flatten(project, timeSec)) {
            is CompGraph.FlattenResult.Ok -> r.layers
            is CompGraph.FlattenResult.Cycle -> emptyList()
        }
        // Codec instance limit: evict decoders for clips not on screen
        // now (phones allow only a handful of concurrent codecs).
        if (decoders.size > 3) {
            val activeIds = flatLayers.map { it.clip.id }.toSet()
            val evict = decoders.keys.filter { it !in activeIds }
            for (id in evict) {
                decoders.remove(id)?.release()
                surfaceTextures.remove(id)?.release()
                oesTextures.remove(id)
            }
        }
        fun drawFor(
            clip: Clip,
            transform: AnimatedTransform,
            matteTextureId: Int = 0,
            matteMode: Int = 0,
            maskTextureId: Int = 0,
        ): LayerDraw? {
            if (clip.kind == LayerKind.MODEL3D ||
                (clip.kind == LayerKind.TEXT && clip.extrudeDepth > 0f)
            ) {
                val mesh = meshCache.getOrPut(clip.id + clip.extrudeDepth) {
                    if (clip.kind == LayerKind.MODEL3D) {
                        val uri = clip.uri
                        if (uri == null) null else runCatching {
                            val bytes = if (uri.startsWith("file://")) {
                                java.io.File(uri.removePrefix("file://"))
                                    .readBytes()
                            } else {
                                context.contentResolver
                                    .openInputStream(Uri.parse(uri))
                                    ?.use { it.readBytes() }
                            }
                            bytes?.let { ModelLoader.load(it, clip.name) }
                        }.getOrNull()
                    } else {
                        val bitmap = Bitmap.createBitmap(
                            256, 64, Bitmap.Config.ARGB_8888,
                        )
                        val canvas = Canvas(bitmap)
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = android.graphics.Color.WHITE
                            textSize = 44f
                            textAlign = Paint.Align.CENTER
                        }
                        canvas.drawText(clip.text ?: clip.name, 128f, 44f, paint)
                        val cols = 96; val rows = 24
                        val alpha = IntArray(cols * rows)
                        for (row in 0 until rows) {
                            for (col in 0 until cols) {
                                alpha[row * cols + col] =
                                    android.graphics.Color.alpha(
                                        bitmap.getPixel(
                                            col * 256 / cols, row * 64 / rows,
                                        )
                                    )
                            }
                        }
                        bitmap.recycle()
                        ModelLoader.extrudedTextMesh(
                            alpha, cols, rows, clip.extrudeDepth,
                        )
                    }
                }
                if (mesh != null && mesh.indices.isNotEmpty()) {
                    val model = Scene3D.layerModel(
                        transform.posX, transform.posY, transform.posZ,
                        clip.rotXDeg, clip.rotYDeg, transform.rotationDeg,
                        transform.effectiveScale, canvasAspect,
                    )
                    val mvp = Scene3D.multiply(
                        Scene3D.viewProjection(
                            ViewMode.ACTIVE_CAMERA, project.camera, canvasAspect,
                        ),
                        model,
                    )
                    val keyLight = project.lights.firstOrNull {
                        it.castsShadow && it.type != LightType.AMBIENT
                    }
                    val lightMvp = if (keyLight != null) {
                        Scene3D.multiply(
                            Scene3D.perspective(60f, 1f, 0.1f, 20f),
                            Scene3D.multiply(
                                Scene3D.rotationX(35f),
                                Scene3D.translation(
                                    -keyLight.x * 2f, keyLight.y * 2f,
                                    -keyLight.z,
                                ),
                            ),
                        )
                    } else Scene3D.identity()
                    val shadowTexture = if (keyLight != null) {
                        activeCompositor?.renderShadowMap(mesh, lightMvp, model)
                            ?: 0
                    } else 0
                    return LayerDraw.Mesh(
                        mesh = mesh, mvp = mvp, model = model,
                        lightMvp = lightMvp,
                        opacity = transform.opacity,
                        material = clip.material,
                        cameraPos = floatArrayOf(
                            project.camera.x, -project.camera.y,
                            -project.camera.z,
                        ),
                        lights = project.lights.ifEmpty { listOf(Light3D()) },
                        shadowMapTextureId = shadowTexture,
                    )
                }
            }
            val base: LayerDraw? = when (clip.kind) {
                LayerKind.VIDEO -> videoLayer(
                    clip, timeSec, canvasAspect, decoders, surfaceTextures,
                    oesTextures, transform, matteTextureId, matteMode,
                    maskTextureId,
                )
                LayerKind.IMAGE -> imageLayer(
                    clip, canvasAspect, imageTextures, transform,
                    matteTextureId, matteMode, maskTextureId,
                )
                LayerKind.TEXT -> textLayer(
                    clip, canvasAspect, imageTextures, transform,
                    matteTextureId, matteMode, maskTextureId,
                )
                else -> LayerDraw.Solid(
                    clip.colorArgb, transform.opacity,
                    matteTextureId, matteMode, maskTextureId,
                )
            }
            val textureId = (base as? LayerDraw.Image)?.textureId ?: 0
            if (clip.puppetPins.isNotEmpty() && textureId != 0) {
                val (_, indices) = PuppetWarp.gridMesh()
                return LayerDraw.Puppet(
                    textureId = textureId,
                    warpedVertices = PuppetWarp.warp(clip.puppetPins),
                    indices = indices,
                    opacity = transform.opacity,
                    scale = transform.effectiveScale,
                    rotationDeg = transform.rotationDeg,
                    offsetX = transform.posX,
                    offsetY = transform.posY,
                )
            }
            if ((clip.is3D || clip.cornerPin.size == 8) && textureId != 0) {
                val lighting = Scene3D.lightingAt(
                    project.lights, transform.posX, transform.posY,
                    transform.posZ, clip.rotXDeg, clip.rotYDeg,
                )
                return LayerDraw.Layer3D(
                    textureId = textureId,
                    mvp = Scene3D.layerMvp(
                        ViewMode.ACTIVE_CAMERA, project.camera, canvasAspect,
                        transform.posX, transform.posY, transform.posZ,
                        clip.rotXDeg, clip.rotYDeg, transform.rotationDeg,
                        transform.effectiveScale,
                    ),
                    opacity = transform.opacity,
                    lightR = lighting.r, lightG = lighting.g,
                    lightB = lighting.b,
                    dofBlur = Scene3D.dofBlur(project.camera, transform.posZ),
                    shadowOffsetX = lighting.shadowOffsetX,
                    shadowOffsetY = lighting.shadowOffsetY,
                    shadowStrength = lighting.shadowStrength,
                    matteTextureId = matteTextureId,
                    matteMode = matteMode,
                    maskTextureId = maskTextureId,
                    cornerPin = clip.cornerPin.toFloatArray(),
                )
            }
            return base
        }
        return flatLayers
            .filter { it.clip.kind != LayerKind.ADJUSTMENT }
            .mapNotNull { flat ->
                val clip = flat.clip
                val transform = CompGraph.compose(
                    flat.parentTransform, resolver.transformAt(clip, timeSec),
                )
                var matteTextureId = 0
                var matteMode = 0
                val comp = activeCompositor
                if (comp != null && clip.matteType != MatteType.NONE &&
                    clip.matteSourceId != null
                ) {
                    val source = (project.clips +
                        project.compositions.flatMap { it.clips })
                        .firstOrNull { it.id == clip.matteSourceId }
                    if (source != null) {
                        val sourceDraw = drawFor(
                            source, resolver.transformAt(source, timeSec),
                        )
                        if (sourceDraw != null) {
                            matteTextureId = comp.renderLayerToTexture(
                                sourceDraw,
                                maxOf(settings.width / 2, 2),
                                maxOf(settings.height / 2, 2),
                                canvasAspect,
                            )
                            matteMode = when (clip.matteType) {
                                MatteType.ALPHA -> 1
                                MatteType.ALPHA_INVERTED -> 2
                                MatteType.LUMA -> 3
                                MatteType.LUMA_INVERTED -> 4
                                MatteType.NONE -> 0
                            }
                        }
                    }
                }
                val maskTextureId = if (!clip.mask.isEmpty) {
                    val key = (clip.id + clip.mask.hashCode() +
                        (timeSec * 10).toInt()).hashCode()
                    if (maskTextures.size > 24 && key !in maskTextures) {
                        val evict = maskTextures.entries.first()
                        if (evict.value != 0) {
                            GLES30.glDeleteTextures(
                                1, intArrayOf(evict.value), 0,
                            )
                        }
                        maskTextures.remove(evict.key)
                    }
                    maskTextures.getOrPut(key) {
                        val bitmap = MaskRenderer.render(
                            clip.mask, timeSec - clip.startSec, 512,
                            (512 / canvasAspect).toInt().coerceAtLeast(2),
                        )
                        if (bitmap != null) {
                            uploadBitmap(bitmap).also { bitmap.recycle() }
                        } else 0
                    }
                } else 0
                drawFor(clip, transform, matteTextureId, matteMode, maskTextureId)
            }
    }

    private fun videoLayer(
        clip: Clip,
        timeSec: Float,
        canvasAspect: Float,
        decoders: HashMap<String, ExportDecoder>,
        surfaceTextures: HashMap<String, SurfaceTexture>,
        oesTextures: HashMap<String, Int>,
        transform: AnimatedTransform,
        matteTextureId: Int = 0,
        matteMode: Int = 0,
        maskTextureId: Int = 0,
    ): LayerDraw? {
        val uri = clip.uri?.let { Uri.parse(it) } ?: return LayerDraw.Solid(clip.colorArgb)
        var decoder = decoders[clip.id]
        if (decoder == null) {
            val texId = GlCompositor.createOesTexture()
            val surfaceTexture = SurfaceTexture(texId)
            val latch = CountDownLatch(1)
            surfaceTexture.setOnFrameAvailableListener { latch.countDown() }
            val created = ExportDecoder(context, uri, Surface(surfaceTexture))
            if (!created.open()) {
                surfaceTexture.release()
                return LayerDraw.Solid(clip.colorArgb)
            }
            created.seekTo(clip.sourceTimeAt(timeSec))
            decoders[clip.id] = created
            surfaceTextures[clip.id] = surfaceTexture
            oesTextures[clip.id] = texId
            decoder = created
        }
        val targetUs = (clip.sourceTimeAt(timeSec) * 1_000_000).toLong()
        val surfaceTexture = surfaceTextures[clip.id]!!
        val frameLatch = CountDownLatch(1)
        surfaceTexture.setOnFrameAvailableListener { frameLatch.countDown() }
        if (decoder.advanceTo(targetUs)) {
            frameLatch.await(500, TimeUnit.MILLISECONDS)
        }
        surfaceTexture.updateTexImage()
        val texMatrix = FloatArray(16)
        surfaceTexture.getTransformMatrix(texMatrix)
        val sourceAspect = if (decoder.videoHeight > 0) {
            if (decoder.rotationDegrees == 90 ||
                decoder.rotationDegrees == 270
            ) {
                decoder.videoHeight.toFloat() / decoder.videoWidth
            } else {
                decoder.videoWidth.toFloat() / decoder.videoHeight
            }
        } else canvasAspect
        val (fitX, fitY) = GlCompositor.fitInside(sourceAspect, canvasAspect)
        return LayerDraw.Video(
            textureId = oesTextures[clip.id]!!,
            texMatrix = texMatrix,
            opacity = transform.opacity,
            scale = transform.effectiveScale,
            rotationDeg = transform.rotationDeg,
            fitX = fitX, fitY = fitY,
            offsetX = transform.posX,
            offsetY = transform.posY,
            matteTextureId = matteTextureId,
            matteMode = matteMode,
            maskTextureId = maskTextureId,
        )
    }

    private fun imageLayer(
        clip: Clip,
        canvasAspect: Float,
        imageTextures: HashMap<String, Int>,
        transform: AnimatedTransform,
        matteTextureId: Int = 0,
        matteMode: Int = 0,
        maskTextureId: Int = 0,
    ): LayerDraw? {
        val uri = clip.uri?.let { Uri.parse(it) } ?: return LayerDraw.Solid(clip.colorArgb)
        val texId = imageTextures.getOrPut(clip.id + "|" + clip.uri) {
            val bitmap = decodeDownsampled(uri, maxEdge = 2048)
            if (bitmap == null) 0
            else uploadBitmap(bitmap).also { bitmap.recycle() }
        }
        if (texId == 0) return LayerDraw.Solid(clip.colorArgb)
        return LayerDraw.Image(
            texId, transform.opacity, transform.effectiveScale,
            transform.rotationDeg, 1f, 1f, transform.posX, transform.posY,
            matteTextureId, matteMode, maskTextureId,
        )
    }

    private fun decodeDownsampled(uri: Uri, maxEdge: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample >
                maxEdge
            ) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        }.getOrNull()
    }

    private fun textLayer(
        clip: Clip,
        canvasAspect: Float,
        imageTextures: HashMap<String, Int>,
        transform: AnimatedTransform,
        matteTextureId: Int = 0,
        matteMode: Int = 0,
        maskTextureId: Int = 0,
    ): LayerDraw {
        val texId = imageTextures.getOrPut(
            clip.id + "|text|" + (clip.text ?: clip.name)
        ) {
            val bitmap = Bitmap.createBitmap(1024, 256, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = 110f
                textAlign = Paint.Align.CENTER
                setShadowLayer(8f, 0f, 4f, android.graphics.Color.BLACK)
            }
            val text = clip.text ?: clip.name
            canvas.drawText(text, 512f, 150f, paint)
            uploadBitmap(bitmap).also { bitmap.recycle() }
        }
        return LayerDraw.Image(
            texId, transform.opacity, transform.effectiveScale,
            transform.rotationDeg, 1f, 1f, transform.posX, transform.posY,
            matteTextureId, matteMode, maskTextureId,
        )
    }

    private fun uploadBitmap(bitmap: Bitmap): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE,
        )
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    companion object { private const val TAG = "ExportEngine" }
}

/** Minimal EGL14 core rendering into the encoder input surface. */
private class EglCore(private val surface: Surface) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    init {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "EGL display nahi mila" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) {
            "EGL initialize fail: ${EGL14.eglGetError()}"
        }
        // Try recordable + depth first, then progressively simpler configs
        // (some OEM drivers reject EGL_RECORDABLE_ANDROID or depth+alpha).
        val configVariants = listOf(
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            ),
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_NONE,
            ),
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_NONE,
            ),
        )
        var config: EGLConfig? = null
        for (attribs in configVariants) {
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (EGL14.eglChooseConfig(
                    display, attribs, 0, configs, 0, 1, numConfigs, 0,
                ) && numConfigs[0] > 0 && configs[0] != null
            ) {
                config = configs[0]
                break
            }
        }
        check(config != null) {
            "EGL config nahi mila: ${EGL14.eglGetError()}"
        }
        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE,
        )
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) {
            "EGL context fail: ${EGL14.eglGetError()}"
        }
        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(
            display, config, surface, surfaceAttribs, 0,
        )
        check(eglSurface != EGL14.EGL_NO_SURFACE) {
            "EGL surface fail: ${EGL14.eglGetError()}"
        }
    }

    fun makeCurrent() {
        check(
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
        ) { "EGL makeCurrent fail: ${EGL14.eglGetError()}" }
    }

    fun setPresentationTime(nanos: Long) {
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, nanos)
    }

    fun swapBuffers() {
        if (!EGL14.eglSwapBuffers(display, eglSurface)) {
            throw IllegalStateException(
                "EGL swapBuffers fail: ${EGL14.eglGetError()}"
            )
        }
    }

    fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, eglSurface)
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context)
            }
            // No eglTerminate: the display is shared with the preview
            // GLSurfaceView; terminating it can kill the preview context.
        }
        surface.release()
    }
}

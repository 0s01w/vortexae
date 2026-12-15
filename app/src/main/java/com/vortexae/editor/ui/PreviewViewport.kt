package com.vortexae.editor.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.vortexae.engine.EngineNative
import com.vortexae.engine.GpuCaps
import com.vortexae.editor.media.GlCompositor
import com.vortexae.editor.media.ColorScopes
import com.vortexae.editor.media.LayerDraw
import com.vortexae.editor.media.LutStore
import com.vortexae.editor.media.ResolvedEffect
import com.vortexae.editor.media.ScopeData
import com.vortexae.editor.media.ShaderStore
import com.vortexae.editor.media.AudioDsp
import com.vortexae.editor.media.MaskRenderer
import com.vortexae.editor.media.ModelLoader
import com.vortexae.editor.media.VideoDecoder
import com.vortexae.editor.model.AnimationMath
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.AnimatedTransform
import com.vortexae.editor.model.CompGraph
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.MatteType
import com.vortexae.editor.model.PuppetWarp
import com.vortexae.editor.model.Scene3D
import com.vortexae.editor.model.TransformResolver
import com.vortexae.editor.model.ViewMode
import com.vortexae.editor.model.formatTimecode
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

/**
 * Live preview: hardware-decoded video (MediaCodec -> SurfaceTexture)
 * composited with image/text layers in OpenGL ES 3.0 over the project
 * background. MVP decodes the topmost video layer; export composites all.
 */
@Composable
fun PreviewViewport(
    project: EditorProject,
    playheadSec: Float,
    playing: Boolean,
    onGpuReport: (GpuCaps) -> Unit,
    modifier: Modifier = Modifier,
    splitX: Float = 2f,
    scopesEnabled: Boolean = false,
    onScopes: (ScopeData) -> Unit = {},
    lutStore: LutStore? = null,
    shaderStore: ShaderStore? = null,
    audioFrames: Map<String, List<AudioDsp.BandFrame>> = emptyMap(),
    viewMode: ViewMode = ViewMode.ACTIVE_CAMERA,
) {
    val context = LocalContext.current
    val renderer = remember { PreviewRenderer(context, onGpuReport, onScopes) }
    val glViewRef = remember {
        java.util.concurrent.atomic.AtomicReference<GLSurfaceView?>()
    }
    DisposableEffect(Unit) {
        onDispose {
            // Release GL/decoder resources on the GL thread, never racing
            // an in-flight frame on the UI thread.
            val view = glViewRef.get()
            if (view != null) {
                view.queueEvent { renderer.releaseAll() }
                view.onPause()
            } else {
                renderer.releaseDecoder()
            }
        }
    }
    val aspect = project.preset.width.toFloat() / project.preset.height
    Box(
        modifier = modifier
            .background(EditorColors.Background)
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .aspectRatio(aspect)
                .fillMaxSize()
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, EditorColors.Border, RoundedCornerShape(6.dp)),
        ) {
            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        // Keep the EGL context across background/foreground
                        // when the driver allows it; renderer also handles
                        // full context loss by rebuilding every GL object.
                        preserveEGLContextOnPause = true
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        glViewRef.set(this)
                    }
                },
                update = {
                    renderer.project = project
                    renderer.playheadSec = playheadSec
                    renderer.playing = playing
                    renderer.splitX = splitX
                    renderer.scopesEnabled = scopesEnabled
                    renderer.lutStore = lutStore
                    renderer.shaderStore = shaderStore
                    renderer.audioFrames = audioFrames
                    renderer.viewMode = viewMode
                },
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                text = "${project.preset.label}  •  ${formatTimecode(playheadSec, project.preset.fps)}",
                color = EditorColors.TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            )
        }
    }
}

private class PreviewRenderer(
    private val context: android.content.Context,
    private val onGpuReport: (GpuCaps) -> Unit,
    private val onScopes: (ScopeData) -> Unit,
) : GLSurfaceView.Renderer {

    @Volatile var project: EditorProject? = null
    @Volatile var playheadSec: Float = 0f
    @Volatile var playing: Boolean = false
    @Volatile var splitX: Float = 2f
    @Volatile var scopesEnabled: Boolean = false
    @Volatile var lutStore: LutStore? = null
    @Volatile var shaderStore: ShaderStore? = null
    @Volatile var audioFrames: Map<String, List<AudioDsp.BandFrame>> = emptyMap()
    @Volatile var viewMode: ViewMode = ViewMode.ACTIVE_CAMERA
    private val meshCache = HashMap<String, ModelLoader.Mesh?>()
    private val maskTextures = HashMap<Int, Int>()
    private var frameCounter = 0
    private val lutCache = HashMap<String, com.vortexae.editor.media.CubeLut?>()
    private val shaderCache = HashMap<String, String?>()

    private var compositor: GlCompositor? = null
    private var width = 0
    private var height = 0
    private var reportedGpu = false
    private val startNs = System.nanoTime()

    private var decoder: VideoDecoder? = null
    private var decoderClipId: String? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var oesTextureId = 0
    private var lastSeekSec = -100f
    private val imageTextures = HashMap<String, Int>()
    private val imageAspects = HashMap<String, Float>()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new surface may mean a brand-new EGL context (background kill,
        // driver reset). Every cached GL id from the old context is stale:
        // drop them without deleting, rebuild compositor + decoder.
        compositor?.abandon()
        compositor = GlCompositor(context).apply { init() }
        imageTextures.clear()
        imageAspects.clear()
        maskTextures.clear()
        meshCache.clear()
        lutCache.clear()
        shaderCache.clear()
        releaseDecoder()
        if (!reportedGpu) {
            reportedGpu = true
            val caps = EngineNative.probeCurrentGlContext()
            // Report on the main thread; this callback runs on GL thread.
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                onGpuReport(caps)
            }
        }
    }

    /** Full teardown; call on the GL thread. */
    fun releaseAll() {
        releaseDecoder()
        if (imageTextures.isNotEmpty()) {
            GLES30.glDeleteTextures(
                imageTextures.size, imageTextures.values.toIntArray(), 0,
            )
            imageTextures.clear()
        }
        if (maskTextures.isNotEmpty()) {
            GLES30.glDeleteTextures(
                maskTextures.size, maskTextures.values.toIntArray(), 0,
            )
            maskTextures.clear()
        }
        compositor?.release()
        compositor = null
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
    }

    override fun onDrawFrame(gl: GL10?) {
        val comp = compositor ?: return
        val proj = project
        if (proj == null || width == 0 || height == 0) {
            comp.draw(maxOf(width, 1), maxOf(height, 1), 0xFF000000, emptyList())
            return
        }
        val timeSec = playheadSec
        val canvasAspect = proj.preset.width.toFloat() / proj.preset.height
        // Recursive precomp flattening (cycle-safe) + parenting.
        val flatLayers = when (val result = CompGraph.flatten(proj, timeSec)) {
            is CompGraph.FlattenResult.Ok -> result.layers
            is CompGraph.FlattenResult.Cycle -> emptyList()
        }
        val resolver = TransformResolver(proj, audioFrames)
        val topVideo = flatLayers.firstOrNull {
            it.clip.kind == LayerKind.VIDEO && it.clip.uri != null
        }?.clip
        syncDecoder(topVideo, timeSec)

        fun layerDrawFor(
            clip: Clip,
            transform: AnimatedTransform,
            matteTextureId: Int = 0,
            matteMode: Int = 0,
            maskTextureId: Int = 0,
        ): LayerDraw {
            // 3D model / extruded text mesh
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
                        canvas.drawText(
                            clip.text ?: clip.name, 128f, 44f, paint,
                        )
                        val cols = 96
                        val rows = 24
                        val alpha = IntArray(cols * rows)
                        for (row in 0 until rows) {
                            for (col in 0 until cols) {
                                val pixel = bitmap.getPixel(
                                    col * 256 / cols, row * 64 / rows,
                                )
                                alpha[row * cols + col] =
                                    android.graphics.Color.alpha(pixel)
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
                            viewMode, proj.camera, canvasAspect,
                        ),
                        model,
                    )
                    val keyLight = proj.lights.firstOrNull {
                        it.castsShadow &&
                            it.type != com.vortexae.editor.model.LightType.AMBIENT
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
                        comp.renderShadowMap(mesh, lightMvp, model)
                    } else 0
                    return LayerDraw.Mesh(
                        mesh = mesh,
                        mvp = mvp,
                        model = model,
                        lightMvp = lightMvp,
                        opacity = transform.opacity,
                        material = clip.material,
                        cameraPos = floatArrayOf(
                            proj.camera.x, -proj.camera.y, -proj.camera.z,
                        ),
                        lights = proj.lights.ifEmpty {
                            listOf(com.vortexae.editor.model.Light3D())
                        },
                        shadowMapTextureId = shadowTexture,
                    )
                }
            }
            val base: LayerDraw = when {
                clip == topVideo -> videoLayer(
                    clip, canvasAspect, transform,
                    matteTextureId, matteMode, maskTextureId,
                )
                clip.kind == LayerKind.IMAGE -> imageLayer(
                    clip, canvasAspect, transform,
                    matteTextureId, matteMode, maskTextureId,
                )
                clip.kind == LayerKind.TEXT -> textLayer(
                    clip, transform, matteTextureId, matteMode, maskTextureId,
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
                    proj.lights, transform.posX, transform.posY,
                    transform.posZ, clip.rotXDeg, clip.rotYDeg,
                )
                return LayerDraw.Layer3D(
                    textureId = textureId,
                    mvp = Scene3D.layerMvp(
                        viewMode, proj.camera, canvasAspect,
                        transform.posX, transform.posY, transform.posZ,
                        clip.rotXDeg, clip.rotYDeg, transform.rotationDeg,
                        transform.effectiveScale,
                    ),
                    opacity = transform.opacity,
                    lightR = lighting.r, lightG = lighting.g,
                    lightB = lighting.b,
                    dofBlur = Scene3D.dofBlur(proj.camera, transform.posZ),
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

        val layers = flatLayers
            .filter { it.clip.kind != LayerKind.ADJUSTMENT }
            .map { flat ->
                val clip = flat.clip
                val own = resolver.transformAt(clip, timeSec)
                val transform = CompGraph.compose(flat.parentTransform, own)
                // Track matte: render source layer alone to a texture.
                var matteTextureId = 0
                var matteMode = 0
                if (clip.matteType != MatteType.NONE && clip.matteSourceId != null) {
                    val source = (proj.clips + proj.compositions.flatMap { it.clips })
                        .firstOrNull { it.id == clip.matteSourceId }
                    if (source != null) {
                        val sourceTransform = resolver.transformAt(source, timeSec)
                        val sourceDraw = layerDrawFor(source, sourceTransform)
                        matteTextureId = comp.renderLayerToTexture(
                            sourceDraw,
                            maxOf(width / 2, 2), maxOf(height / 2, 2),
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
                val maskTextureId = if (!clip.mask.isEmpty) {
                    val key = (clip.id + clip.mask.hashCode() +
                        (timeSec * 10).toInt()).hashCode()
                    if (maskTextures.size > 24 && key !in maskTextures) {
                        // Bounded cache: keyframed masks would otherwise
                        // leak a GL texture every 0.1s forever.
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
                layerDrawFor(clip, transform, matteTextureId, matteMode, maskTextureId)
            }
        val patternTime = (System.nanoTime() - startNs) / 1_000_000_000f
        // Effects flatten across layers; adjustment layers contribute
        // their effects to everything below them.
        val effects = ResolvedEffect.resolve(
            flatLayers.flatMap { it.clip.effects },
            lutProvider = { name ->
                lutCache.getOrPut(name) { lutStore?.load(name) }
            },
            shaderProvider = { name ->
                shaderCache.getOrPut(name) { shaderStore?.loadCode(name) }
            },
        )
        comp.draw(
            width, height, proj.preset.backgroundColorArgb, layers,
            patternTimeSec = patternTime,
            effects = effects,
            splitX = splitX,
            timeSec = timeSec,
        )
        frameCounter++
        if (scopesEnabled && frameCounter % 20 == 0) {
            readScopes()
        }
    }

    private fun syncDecoder(topVideo: Clip?, timeSec: Float) {
        if (topVideo == null) {
            if (decoder != null) releaseDecoder()
            return
        }
        if (decoderClipId != topVideo.id) {
            releaseDecoder()
            oesTextureId = GlCompositor.createOesTexture()
            val st = SurfaceTexture(oesTextureId)
            surfaceTexture = st
            val created = VideoDecoder(
                context, Uri.parse(topVideo.uri), Surface(st),
            )
            decoder = created
            decoderClipId = topVideo.id
            lastSeekSec = topVideo.sourceTimeAt(timeSec)
            created.start(lastSeekSec)
        }
        val dec = decoder ?: return
        dec.playing = playing
        val sourceTime = topVideo.sourceTimeAt(timeSec)
        if (!playing && abs(sourceTime - lastSeekSec) > 0.05f) {
            dec.seekTo(sourceTime)
            lastSeekSec = sourceTime
        }
    }

    private fun videoLayer(
        clip: Clip,
        canvasAspect: Float,
        transform: AnimatedTransform,
        matteTextureId: Int = 0,
        matteMode: Int = 0,
        maskTextureId: Int = 0,
    ): LayerDraw {
        val st = surfaceTexture ?: return LayerDraw.Solid(clip.colorArgb)
        val dec = decoder ?: return LayerDraw.Solid(clip.colorArgb)
        st.updateTexImage()
        val texMatrix = FloatArray(16)
        st.getTransformMatrix(texMatrix)
        val sourceAspect = if (dec.videoHeight > 0) {
            if (dec.rotationDegrees == 90 || dec.rotationDegrees == 270) {
                dec.videoHeight.toFloat() / dec.videoWidth
            } else {
                dec.videoWidth.toFloat() / dec.videoHeight
            }
        } else canvasAspect
        val (fitX, fitY) = GlCompositor.fitInside(sourceAspect, canvasAspect)
        return LayerDraw.Video(
            textureId = oesTextureId,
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
        transform: AnimatedTransform,
        matteTextureId: Int = 0,
        matteMode: Int = 0,
        maskTextureId: Int = 0,
    ): LayerDraw {
        val uri = clip.uri ?: return LayerDraw.Solid(clip.colorArgb)
        val cacheKey = clip.id + "|" + uri
        val texId = imageTextures.getOrPut(cacheKey) {
            val bitmap = decodeDownsampled(uri, maxEdge = 2048)
            if (bitmap == null) {
                0 // failure sentinel: do not re-decode every frame
            } else {
                imageAspects[cacheKey] =
                    if (bitmap.height > 0) {
                        bitmap.width.toFloat() / bitmap.height
                    } else canvasAspect
                uploadBitmap(bitmap).also { bitmap.recycle() }
            }
        }
        if (texId == 0) return LayerDraw.Solid(clip.colorArgb)
        val (fitX, fitY) = GlCompositor.fitInside(
            imageAspects[cacheKey] ?: canvasAspect, canvasAspect,
        )
        return LayerDraw.Image(
            texId, transform.opacity, transform.effectiveScale,
            transform.rotationDeg, fitX, fitY, transform.posX, transform.posY,
            matteTextureId, matteMode, maskTextureId,
        )
    }

    private fun textLayer(
        clip: Clip,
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
            canvas.drawText(clip.text ?: clip.name, 512f, 150f, paint)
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
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    private var scopesBuffer: java.nio.ByteBuffer? = null

    private fun readScopes() {
        val sampleW = 128
        val sampleH = 72
        if (width <= 0 || height <= 0) return
        val needed = width * height * 4
        val buffer = scopesBuffer?.takeIf { it.capacity() >= needed }
            ?: java.nio.ByteBuffer.allocateDirect(needed)
                .order(java.nio.ByteOrder.nativeOrder())
                .also { scopesBuffer = it }
        buffer.clear()
        GLES30.glReadPixels(
            0, 0, width, height,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer,
        )
        val pixels = IntArray(sampleW * sampleH)
        for (y in 0 until sampleH) {
            for (x in 0 until sampleW) {
                val srcX = x * width / sampleW
                val srcY = y * height / sampleH
                val index = (srcY * width + srcX) * 4
                val r = buffer.get(index).toInt() and 0xFF
                val g = buffer.get(index + 1).toInt() and 0xFF
                val b = buffer.get(index + 2).toInt() and 0xFF
                pixels[y * sampleW + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val scopes = ColorScopes.compute(pixels, sampleW, sampleH)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            onScopes(scopes)
        }
    }

    fun releaseDecoder() {
        decoder?.release()
        decoder = null
        decoderClipId = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
    }

    /** Decode an image capped at [maxEdge] px (full-res photos OOM). */
    private fun decodeDownsampled(uri: String, maxEdge: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(Uri.parse(uri))?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample >
                maxEdge
            ) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
            }
            context.contentResolver.openInputStream(Uri.parse(uri))?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        }.getOrNull()
    }
}

package com.vortexae.editor.media

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.util.Log
import com.vortexae.editor.model.EffectCatalog
import com.vortexae.editor.model.EffectDef
import com.vortexae.editor.model.EffectInstance
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/** An effect ready to render: catalog def + instance + resolved assets. */
data class ResolvedEffect(
    val instance: EffectInstance,
    val def: EffectDef,
    val lut: CubeLut? = null,
    val customCode: String? = null,
) {
    companion object {
        fun resolve(
            effects: List<EffectInstance>,
            lutProvider: (String) -> CubeLut?,
            shaderProvider: (String) -> String?,
        ): List<ResolvedEffect> = effects.filter { it.enabled }.mapNotNull { instance ->
            val def = EffectCatalog.byType(instance.type) ?: return@mapNotNull null
            ResolvedEffect(
                instance = instance,
                def = def,
                lut = if (def.needsLut) {
                    instance.stringParam?.let(lutProvider)
                } else null,
                customCode = if (def.needsCustomShader) {
                    instance.stringParam?.let(shaderProvider)
                } else null,
            )
        }
    }
}

/** One drawable layer for [GlCompositor.draw]. */
sealed interface LayerDraw {
    data class Video(
        val textureId: Int,
        val texMatrix: FloatArray,
        val opacity: Float,
        val scale: Float,
        val rotationDeg: Float,
        val fitX: Float,
        val fitY: Float,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val matteTextureId: Int = 0,
        val matteMode: Int = 0,
        val maskTextureId: Int = 0,
    ) : LayerDraw

    data class Image(
        val textureId: Int,
        val opacity: Float,
        val scale: Float,
        val rotationDeg: Float,
        val fitX: Float,
        val fitY: Float,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val matteTextureId: Int = 0,
        val matteMode: Int = 0,
        val maskTextureId: Int = 0,
    ) : LayerDraw

    /** True 3D quad layer with perspective MVP + lighting + DOF. */
    data class Layer3D(
        val textureId: Int,
        val mvp: FloatArray,
        val opacity: Float,
        val lightR: Float = 1f,
        val lightG: Float = 1f,
        val lightB: Float = 1f,
        val dofBlur: Float = 0f,
        val shadowOffsetX: Float = 0f,
        val shadowOffsetY: Float = 0f,
        val shadowStrength: Float = 0f,
        val matteTextureId: Int = 0,
        val matteMode: Int = 0,
        val maskTextureId: Int = 0,
        /** Corner-pin homography corners; empty = plain quad. */
        val cornerPin: FloatArray = FloatArray(0),
    ) : LayerDraw

    /** 3D model / extruded text mesh with PBR material + shadow map. */
    data class Mesh(
        val mesh: ModelLoader.Mesh,
        val mvp: FloatArray,
        val model: FloatArray,
        val lightMvp: FloatArray,
        val opacity: Float,
        val material: com.vortexae.editor.model.PbrMaterial,
        val cameraPos: FloatArray,
        val lights: List<com.vortexae.editor.model.Light3D>,
        val shadowMapTextureId: Int = 0,
    ) : LayerDraw

    /** Puppet-pin warped textured mesh. */
    data class Puppet(
        val textureId: Int,
        val warpedVertices: FloatArray,
        val indices: ShortArray,
        val opacity: Float,
        val scale: Float,
        val rotationDeg: Float,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
    ) : LayerDraw

    data class Solid(
        val argb: Long,
        val opacity: Float = 1f,
        val matteTextureId: Int = 0,
        val matteMode: Int = 0,
        val maskTextureId: Int = 0,
    ) : LayerDraw
}

/**
 * OpenGL ES 3.0 layer compositor shared by preview and export.
 * Draws bottom-to-top with alpha blending over the project background.
 * All calls must happen on a thread with a current GL context.
 */
class GlCompositor(private val context: Context) {
    private var videoProgram = 0
    private var imageProgram = 0
    private var solidProgram = 0
    private var patternProgram = 0
    private var compareProgram = 0
    private var layer3dProgram = 0
    private var meshProgram = 0
    private var shadowDepthProgram = 0
    private var puppetProgram = 0
    private var shadowFbo: Fbo? = null
    private var currentWidth = 1
    private var currentHeight = 1
    private val effectPrograms = HashMap<String, Int>()
    private val customPrograms = HashMap<Int, Int>()
    private val lutTextures = HashMap<String, Int>()

    /** Last custom-shader compile error (diagnostics for the editor UI). */
    @Volatile var lastShaderError: String? = null
        private set

    private class Fbo(
        val framebuffer: Int,
        val texture: Int,
        val width: Int,
        val height: Int,
        val depthRenderbuffer: Int = 0,
    )
    private var sceneFbo: Fbo? = null
    private var pingFbo: Fbo? = null
    private var pongFbo: Fbo? = null
    // Rotating matte FBO pool: several layers can use distinct mattes in
    // one frame without overwriting each other.
    private val matteFbos = arrayOfNulls<Fbo>(4)
    private var matteFboIndex = 0
    private val uniformCache = HashMap<String, Int>()
    private val bufferCache = HashMap<Int, java.nio.FloatBuffer>()
    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        val vertex = readAsset("shaders/preview.vert")
        videoProgram = buildProgram(vertex, readAsset("shaders/video_external.frag"))
        imageProgram = buildProgram(vertex, readAsset("shaders/image.frag"))
        solidProgram = buildProgram(vertex, readAsset("shaders/solid.frag"))
        patternProgram = buildProgram(vertex, readAsset("shaders/preview.frag"))
        compareProgram = buildProgram(vertex, readAsset("shaders/compare.frag"))
        layer3dProgram = buildProgram(
            readAsset("shaders/layer3d.vert"),
            readAsset("shaders/layer3d.frag"),
        )
        meshProgram = buildProgram(
            readAsset("shaders/mesh.vert"),
            readAsset("shaders/mesh.frag"),
        )
        shadowDepthProgram = buildProgram(
            readAsset("shaders/shadow_depth.vert"),
            readAsset("shaders/shadow_depth.frag"),
        )
        puppetProgram = buildProgram(
            readAsset("shaders/puppet.vert"),
            readAsset("shaders/layer3d.frag"),
        )
    }

    /** Delete every GL object. Must run on the GL thread, context current. */
    fun release() {
        listOf(
            videoProgram, imageProgram, solidProgram, patternProgram,
            compareProgram, layer3dProgram, meshProgram, shadowDepthProgram,
            puppetProgram,
        ).plus(effectPrograms.values).plus(customPrograms.values)
            .filter { it != 0 }
            .forEach { GLES30.glDeleteProgram(it) }
        if (lutTextures.isNotEmpty()) {
            GLES30.glDeleteTextures(
                lutTextures.size, lutTextures.values.toIntArray(), 0,
            )
        }
        listOf(sceneFbo, pingFbo, pongFbo, shadowFbo).forEach { fbo ->
            if (fbo != null) deleteFbo(fbo)
        }
        matteFbos.forEach { fbo -> if (fbo != null) deleteFbo(fbo) }
        abandon()
    }

    /**
     * Drop all GL handles WITHOUT deleting: for EGL context loss, where the
     * old objects are already gone and deleting stale ids in the new
     * context could destroy unrelated objects.
     */
    fun abandon() {
        videoProgram = 0; imageProgram = 0; solidProgram = 0
        patternProgram = 0; compareProgram = 0; layer3dProgram = 0
        meshProgram = 0; shadowDepthProgram = 0; puppetProgram = 0
        effectPrograms.clear(); customPrograms.clear(); lutTextures.clear()
        uniformCache.clear(); bufferCache.clear()
        sceneFbo = null; pingFbo = null; pongFbo = null; shadowFbo = null
        matteFbos.fill(null)
        initialized = false
    }

    private fun deleteFbo(fbo: Fbo) {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo.framebuffer), 0)
        GLES30.glDeleteTextures(1, intArrayOf(fbo.texture), 0)
        if (fbo.depthRenderbuffer != 0) {
            GLES30.glDeleteRenderbuffers(1, intArrayOf(fbo.depthRenderbuffer), 0)
        }
    }

    fun draw(
        width: Int,
        height: Int,
        backgroundArgb: Long,
        layersBottomToTop: List<LayerDraw>,
        patternTimeSec: Float = 0f,
        effects: List<ResolvedEffect> = emptyList(),
        /** 0..1 enables split compare; >1 disables. */
        splitX: Float = 2f,
        timeSec: Float = 0f,
    ) {
        val activeEffects = effects.filter { it.instance.enabled }
        if (activeEffects.isEmpty() && splitX > 1f) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            drawScene(width, height, backgroundArgb, layersBottomToTop, patternTimeSec)
            return
        }
        // Scene -> FBO, then effect passes ping-pong, then compare/final.
        val scene = ensureFbo(sceneFbo, width, height).also { sceneFbo = it }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scene.framebuffer)
        drawScene(width, height, backgroundArgb, layersBottomToTop, patternTimeSec)

        var inputTexture = scene.texture
        var ping = ensureFbo(pingFbo, width, height).also { pingFbo = it }
        var pong = ensureFbo(pongFbo, width, height).also { pongFbo = it }
        var outputIsPing = true
        for (effect in activeEffects) {
            val target = if (outputIsPing) ping else pong
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
            val ok = drawEffectPass(effect, inputTexture, width, height, timeSec)
            if (ok) {
                inputTexture = target.texture
                outputIsPing = !outputIsPing
            }
            // On failure (bad custom shader) the pass is skipped: the
            // previous image flows through untouched (GPU fallback).
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        if (splitX <= 1f && compareProgram != 0) {
            GLES30.glUseProgram(compareProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scene.texture)
            GLES30.glUniform1i(uniform(compareProgram, "u_before"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexture)
            GLES30.glUniform1i(uniform(compareProgram, "u_after"), 1)
            GLES30.glUniform1f(uniform(compareProgram, "u_splitX"), splitX)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        } else {
            drawTextureFullscreen(inputTexture)
        }
        GLES30.glUseProgram(0)
    }

    private fun drawScene(
        width: Int,
        height: Int,
        backgroundArgb: Long,
        layersBottomToTop: List<LayerDraw>,
        patternTimeSec: Float,
    ) {
        currentWidth = width; currentHeight = height
        GLES30.glViewport(0, 0, width, height)
        val (r, g, b, a) = argbToFloats(backgroundArgb)
        GLES30.glClearColor(r, g, b, a)
        GLES30.glClear(
            GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT
        )
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        if (layersBottomToTop.isEmpty()) {
            drawPattern(width, height, patternTimeSec)
        }
        val aspect = if (height > 0) width.toFloat() / height else 1f
        for (layer in layersBottomToTop) {
            when (layer) {
                is LayerDraw.Video -> drawVideo(layer, aspect)
                is LayerDraw.Image -> drawImage(layer, aspect)
                is LayerDraw.Solid -> drawSolid(layer)
                is LayerDraw.Layer3D -> drawLayer3D(layer)
                is LayerDraw.Mesh -> drawMesh(layer)
                is LayerDraw.Puppet -> drawPuppet(layer, aspect)
            }
        }
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(0)
    }

    private fun ensureFbo(existing: Fbo?, width: Int, height: Int): Fbo {
        if (existing != null && existing.width == width && existing.height == height) {
            return existing
        }
        if (existing != null) deleteFbo(existing)
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        // Depth attachment: 3D/mesh layers depth-test into FBOs (effects
        // path, mattes, shadow map). Without it, depth behavior is
        // driver-dependent and shadow mapping breaks on Mali.
        val depthIds = IntArray(1)
        GLES30.glGenRenderbuffers(1, depthIds, 0)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, depthIds[0])
        GLES30.glRenderbufferStorage(
            GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, width, height,
        )
        val fboIds = IntArray(1)
        GLES30.glGenFramebuffers(1, fboIds, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, texIds[0], 0,
        )
        GLES30.glFramebufferRenderbuffer(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_RENDERBUFFER, depthIds[0],
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "FBO incomplete: status=$status ${width}x$height")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)
        return Fbo(fboIds[0], texIds[0], width, height, depthIds[0])
    }

    /** Returns false when the effect could not run (fallback: skip). */
    private fun drawEffectPass(
        effect: ResolvedEffect,
        inputTexture: Int,
        width: Int,
        height: Int,
        timeSec: Float,
    ): Boolean {
        val program = programFor(effect) ?: return false
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexture)
        GLES30.glUniform1i(uniform(program, "u_texture"), 0)
        GLES30.glUniform2f(
            uniform(program, "u_resolution"), width.toFloat(), height.toFloat(),
        )
        GLES30.glUniform1f(
            uniform(program, "u_time"),
            // Wrap: mediump float loses precision on large time values.
            timeSec % 3600f,
        )
        val params = effect.def.uniformValues(effect.instance)
        GLES30.glUniform1fv(uniform(program, "u_params"), 8, params, 0)
        if (effect.def.needsLut) {
            val lut = effect.lut ?: return false
            val lutTexture = lutTextureFor(lut)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture)
            GLES30.glUniform1i(uniform(program, "u_lut"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return true
    }

    private fun programFor(effect: ResolvedEffect): Int? {
        if (effect.def.needsCustomShader) {
            val code = effect.customCode ?: run {
                lastShaderError = "Custom shader not found: ${effect.instance.stringParam}"
                return null
            }
            val hash = code.hashCode()
            customPrograms[hash]?.let { return if (it == 0) null else it }
            val vertex = readAsset("shaders/preview.vert")
            val program = buildProgram(vertex, ShaderLint.wrap(code), reportError = true)
            if (customPrograms.size >= 16) {
                val evict = customPrograms.entries.first()
                if (evict.value != 0) GLES30.glDeleteProgram(evict.value)
                customPrograms.remove(evict.key)
            }
            customPrograms[hash] = program
            return if (program == 0) null else program
        }
        effectPrograms[effect.def.type]?.let { return if (it == 0) null else it }
        val vertex = readAsset("shaders/preview.vert")
        val program = buildProgram(vertex, readAsset(effect.def.shaderAsset))
        effectPrograms[effect.def.type] = program
        return if (program == 0) null else program
    }

    private fun lutTextureFor(lut: CubeLut): Int {
        val key = lut.title + "/" + lut.size
        lutTextures[key]?.let { return it }
        val size = lut.size
        val bytes = ByteBuffer.allocateDirect(size * size * size * 3)
            .order(ByteOrder.nativeOrder())
        for (value in lut.data) {
            bytes.put((value.coerceIn(0f, 1f) * 255f).toInt().toByte())
        }
        bytes.position(0)
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8, size, size, size, 0,
            GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, bytes,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        if (lutTextures.size >= 8) {
            val evict = lutTextures.entries.first()
            GLES30.glDeleteTextures(1, intArrayOf(evict.value), 0)
            lutTextures.remove(evict.key)
        }
        lutTextures[key] = ids[0]
        return ids[0]
    }

    private fun drawTextureFullscreen(textureId: Int) {
        // Reuse the solid program path via a tiny passthrough: image program
        // with identity transform (note image.frag flips Y for bitmaps, so
        // use the compare program with split at 0 = all "after").
        if (compareProgram != 0) {
            GLES30.glUseProgram(compareProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glUniform1i(uniform(compareProgram, "u_before"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glUniform1i(uniform(compareProgram, "u_after"), 1)
            GLES30.glUniform1f(uniform(compareProgram, "u_splitX"), 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
    }

    private fun drawPattern(width: Int, height: Int, timeSec: Float) {
        if (patternProgram == 0) return
        GLES30.glUseProgram(patternProgram)
        GLES30.glUniform1f(uniform(patternProgram, "u_time"), timeSec % 3600f)
        GLES30.glUniform2f(
            uniform(patternProgram, "u_resolution"),
            width.toFloat(), height.toFloat(),
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun bindMatteMask(
        program: Int,
        matteTextureId: Int,
        matteMode: Int,
        maskTextureId: Int,
    ) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, matteTextureId)
        GLES30.glUniform1i(uniform(program, "u_matte"), 2)
        GLES30.glUniform1i(
            uniform(program, "u_matteMode"),
            if (matteTextureId != 0) matteMode else 0,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTextureId)
        GLES30.glUniform1i(uniform(program, "u_mask"), 3)
        GLES30.glUniform1i(
            uniform(program, "u_useMask"),
            if (maskTextureId != 0) 1 else 0,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /**
     * Render one layer alone into a texture (for track mattes).
     * Returns texture id or 0. Caller keeps size modest (preview res).
     */
    fun renderLayerToTexture(
        layer: LayerDraw,
        width: Int,
        height: Int,
        canvasAspect: Float,
    ): Int {
        val slot = matteFboIndex % matteFbos.size
        matteFboIndex++
        val fbo = ensureFbo(matteFbos[slot], width, height)
            .also { matteFbos[slot] = it }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.framebuffer)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(
            GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT
        )
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        when (layer) {
            is LayerDraw.Video -> drawVideo(layer, canvasAspect)
            is LayerDraw.Image -> drawImage(layer, canvasAspect)
            is LayerDraw.Solid -> drawSolid(layer)
            is LayerDraw.Layer3D -> drawLayer3D(layer)
            is LayerDraw.Mesh -> drawMesh(layer)
            is LayerDraw.Puppet -> drawPuppet(layer, canvasAspect)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return fbo.texture
    }


    private fun floatBuffer(values: FloatArray): java.nio.FloatBuffer {
        val cached = bufferCache[values.size]
        val buffer = if (cached != null && cached.capacity() >= values.size) {
            cached
        } else {
            ByteBuffer.allocateDirect(values.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
                .also { bufferCache[values.size] = it }
        }
        buffer.clear()
        buffer.put(values)
        buffer.position(0)
        return buffer
    }

    private fun drawLayer3D(layer: LayerDraw.Layer3D) {
        if (layer3dProgram == 0 || layer.textureId == 0) return
        GLES30.glUseProgram(layer3dProgram)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        // Quad corners, optionally corner-pinned (normalized -> NDC-ish
        // local space -1..1; MVP still applies on top).
        val corners = if (layer.cornerPin.size == 8) {
            FloatArray(12) { i ->
                val corner = i / 3
                when (i % 3) {
                    0 -> layer.cornerPin[corner * 2] * 2f - 1f
                    1 -> 1f - layer.cornerPin[corner * 2 + 1] * 2f
                    else -> 0f
                }
            }
        } else {
            floatArrayOf(-1f, -1f, 0f, 1f, -1f, 0f, 1f, 1f, 0f, -1f, 1f, 0f)
        }
        // Order corners BL, BR, TR, TL for triangle strip via indices.
        val positions = floatArrayOf(
            corners[9], corners[10], corners[11],
            corners[6], corners[7], corners[8],
            corners[0], corners[1], corners[2],
            corners[3], corners[4], corners[5],
        )
        val uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layer.textureId)
        GLES30.glUniform1i(uniform(layer3dProgram, "u_image"), 0)
        GLES30.glUniformMatrix4fv(uniform(layer3dProgram, "u_mvp"), 1, false, layer.mvp, 0)
        GLES30.glUniform1f(uniform(layer3dProgram, "u_opacity"), layer.opacity)
        GLES30.glUniform3f(
            uniform(layer3dProgram, "u_lightColor"),
            layer.lightR, layer.lightG, layer.lightB,
        )
        GLES30.glUniform1f(uniform(layer3dProgram, "u_dofBlur"), layer.dofBlur)
        GLES30.glUniform2f(
            uniform(layer3dProgram, "u_shadowOffset"),
            layer.shadowOffsetX, layer.shadowOffsetY,
        )
        GLES30.glUniform1f(
            uniform(layer3dProgram, "u_shadowStrength"), layer.shadowStrength,
        )
        GLES30.glUniform2f(
            uniform(layer3dProgram, "u_screenUvScale"),
            1f / currentWidth.coerceAtLeast(1),
            1f / currentHeight.coerceAtLeast(1),
        )
        bindMatteMask(layer3dProgram, layer.matteTextureId, layer.matteMode, layer.maskTextureId)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, floatBuffer(positions))
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 0, floatBuffer(uvs))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
    }

    /** Render mesh depth from the key light into the shadow map. */
    fun renderShadowMap(mesh: ModelLoader.Mesh, lightMvp: FloatArray, model: FloatArray): Int {
        if (shadowDepthProgram == 0) return 0
        val fbo = ensureFbo(shadowFbo, 512, 512).also { shadowFbo = it }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.framebuffer)
        GLES30.glViewport(0, 0, 512, 512)
        GLES30.glClearColor(1f, 1f, 1f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(shadowDepthProgram)
        GLES30.glUniformMatrix4fv(uniform(shadowDepthProgram, "u_lightMvp"), 1, false, lightMvp, 0)
        GLES30.glUniformMatrix4fv(uniform(shadowDepthProgram, "u_model"), 1, false, model, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(
            0, 3, GLES30.GL_FLOAT, false, 32, floatBuffer(mesh.vertices),
        )
        val indexBuffer = ByteBuffer.allocateDirect(mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer()
            .apply { put(mesh.indices); position(0) }
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES, mesh.indices.size,
            GLES30.GL_UNSIGNED_INT, indexBuffer,
        )
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, currentWidth, currentHeight)
        return fbo.texture
    }

    private fun drawMesh(layer: LayerDraw.Mesh) {
        if (meshProgram == 0) return
        GLES30.glUseProgram(meshProgram)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        val material = layer.material
        val (br, bg, bb, ba) = argbToFloats(material.baseColorArgb)
        val (er, eg, eb, _) = argbToFloats(material.emissiveArgb)
        GLES30.glUniformMatrix4fv(uniform(meshProgram, "u_mvp"), 1, false, layer.mvp, 0)
        GLES30.glUniformMatrix4fv(uniform(meshProgram, "u_model"), 1, false, layer.model, 0)
        GLES30.glUniformMatrix4fv(uniform(meshProgram, "u_lightMvp"), 1, false, layer.lightMvp, 0)
        GLES30.glUniform4f(uniform(meshProgram, "u_baseColor"), br, bg, bb, ba)
        GLES30.glUniform1f(uniform(meshProgram, "u_metallic"), material.metallic)
        GLES30.glUniform1f(uniform(meshProgram, "u_roughness"), material.roughness)
        GLES30.glUniform3f(uniform(meshProgram, "u_emissive"), er, eg, eb)
        GLES30.glUniform1f(uniform(meshProgram, "u_opacity"), layer.opacity)
        GLES30.glUniform3f(
            uniform(meshProgram, "u_cameraPos"),
            layer.cameraPos.getOrElse(0) { 0f },
            layer.cameraPos.getOrElse(1) { 0f },
            layer.cameraPos.getOrElse(2) { -2.2f },
        )
        val lights = layer.lights.take(4)
        GLES30.glUniform1i(uniform(meshProgram, "u_lightCount"), lights.size)
        lights.forEachIndexed { i, light ->
            val type = when (light.type) {
                com.vortexae.editor.model.LightType.POINT -> 0f
                com.vortexae.editor.model.LightType.SPOT -> 1f
                com.vortexae.editor.model.LightType.AMBIENT -> 2f
            }
            GLES30.glUniform4f(
                uniform(meshProgram, "u_lightPosType[$i]"),
                light.x * 2f, -light.y * 2f, -light.z, type,
            )
            val (lr, lg, lb, _) = argbToFloats(light.colorArgb)
            GLES30.glUniform4f(
                uniform(meshProgram, "u_lightColorInt[$i]"),
                lr, lg, lb, light.intensity,
            )
            GLES30.glUniform4f(
                uniform(meshProgram, "u_lightDirCone[$i]"),
                light.dirX, -light.dirY, -light.dirZ,
                kotlin.math.cos(Math.toRadians(light.coneAngleDeg.toDouble())).toFloat(),
            )
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layer.shadowMapTextureId)
        GLES30.glUniform1i(uniform(meshProgram, "u_shadowMap"), 4)
        GLES30.glUniform1i(
            uniform(meshProgram, "u_useShadowMap"),
            if (layer.shadowMapTextureId != 0) 1 else 0,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val vertexBuffer = floatBuffer(layer.mesh.vertices)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, vertexBuffer)
        GLES30.glEnableVertexAttribArray(1)
        vertexBuffer.position(3)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 32, vertexBuffer)
        GLES30.glEnableVertexAttribArray(2)
        vertexBuffer.position(6)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, 32, vertexBuffer)
        val indexBuffer = ByteBuffer.allocateDirect(layer.mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer()
            .apply { put(layer.mesh.indices); position(0) }
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES, layer.mesh.indices.size,
            GLES30.GL_UNSIGNED_INT, indexBuffer,
        )
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawPuppet(layer: LayerDraw.Puppet, aspect: Float) {
        if (puppetProgram == 0 || layer.textureId == 0) return
        GLES30.glUseProgram(puppetProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layer.textureId)
        GLES30.glUniform1i(uniform(puppetProgram, "u_image"), 0)
        GLES30.glUniform1f(uniform(puppetProgram, "u_opacity"), layer.opacity)
        GLES30.glUniform3f(uniform(puppetProgram, "u_lightColor"), 1f, 1f, 1f)
        GLES30.glUniform1f(uniform(puppetProgram, "u_dofBlur"), 0f)
        GLES30.glUniform2f(uniform(puppetProgram, "u_shadowOffset"), 0f, 0f)
        GLES30.glUniform1f(uniform(puppetProgram, "u_shadowStrength"), 0f)
        GLES30.glUniform2f(uniform(puppetProgram, "u_screenUvScale"), 0f, 0f)
        bindMatteMask(puppetProgram, 0, 0, 0)
        GLES30.glUniform2f(
            uniform(puppetProgram, "u_offset"), layer.offsetX, -layer.offsetY,
        )
        GLES30.glUniform1f(uniform(puppetProgram, "u_scale"), layer.scale)
        GLES30.glUniform1f(
            uniform(puppetProgram, "u_rotation"),
            -Math.toRadians(layer.rotationDeg.toDouble()).toFloat(),
        )
        GLES30.glUniform1f(uniform(puppetProgram, "u_aspect"), aspect)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(
            0, 2, GLES30.GL_FLOAT, false, 0, floatBuffer(layer.warpedVertices),
        )
        // UVs are the rest grid positions.
        val grid = com.vortexae.editor.model.PuppetWarp.GRID
        val (rest, _) = com.vortexae.editor.model.PuppetWarp.gridMesh(grid)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 0, floatBuffer(rest))
        val indexBuffer = ByteBuffer.allocateDirect(layer.indices.size * 2)
            .order(ByteOrder.nativeOrder()).asShortBuffer()
            .apply { put(layer.indices); position(0) }
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES, layer.indices.size,
            GLES30.GL_UNSIGNED_SHORT, indexBuffer,
        )
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawVideo(layer: LayerDraw.Video, aspect: Float) {
        if (videoProgram == 0 || layer.textureId == 0) return
        GLES30.glUseProgram(videoProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, layer.textureId)
        GLES30.glUniform1i(uniform(videoProgram, "u_video"), 0)
        GLES30.glUniformMatrix4fv(uniform(videoProgram, "u_texMatrix"), 1, false, layer.texMatrix, 0)
        GLES30.glUniformMatrix4fv(
            uniform(videoProgram, "u_model"), 1, false,
            layerMatrix(layer.scale, layer.rotationDeg, aspect, -layer.offsetX, layer.offsetY), 0,
        )
        GLES30.glUniform1f(uniform(videoProgram, "u_opacity"), layer.opacity)
        GLES30.glUniform2f(uniform(videoProgram, "u_fit"), layer.fitX, layer.fitY)
        bindMatteMask(videoProgram, layer.matteTextureId, layer.matteMode, layer.maskTextureId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    private fun drawImage(layer: LayerDraw.Image, aspect: Float) {
        if (imageProgram == 0 || layer.textureId == 0) return
        GLES30.glUseProgram(imageProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layer.textureId)
        GLES30.glUniform1i(uniform(imageProgram, "u_image"), 0)
        GLES30.glUniformMatrix4fv(
            uniform(imageProgram, "u_model"), 1, false,
            layerMatrix(layer.scale, layer.rotationDeg, aspect, -layer.offsetX, layer.offsetY), 0,
        )
        GLES30.glUniform1f(uniform(imageProgram, "u_opacity"), layer.opacity)
        GLES30.glUniform2f(uniform(imageProgram, "u_fit"), layer.fitX, layer.fitY)
        bindMatteMask(imageProgram, layer.matteTextureId, layer.matteMode, layer.maskTextureId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun drawSolid(layer: LayerDraw.Solid) {
        if (solidProgram == 0) return
        val (r, g, b, a) = argbToFloats(layer.argb)
        GLES30.glUseProgram(solidProgram)
        GLES30.glUniform4f(uniform(solidProgram, "u_color"), r, g, b, a)
        GLES30.glUniform1f(uniform(solidProgram, "u_opacity"), layer.opacity)
        bindMatteMask(solidProgram, layer.matteTextureId, layer.matteMode, layer.maskTextureId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun uniform(program: Int, name: String): Int =
        uniformCache.getOrPut("$program:$name") {
            GLES30.glGetUniformLocation(program, name)
        }

    private fun readAsset(path: String): String = runCatching {
        context.assets.open(path).bufferedReader().use { it.readText() }
    }.getOrElse {
        Log.e(TAG, "Missing shader asset $path", it)
        ""
    }

    private fun buildProgram(
        vertexSource: String,
        fragmentSource: String,
        reportError: Boolean = false,
    ): Int {
        if (vertexSource.isBlank() || fragmentSource.isBlank()) return 0
        val vertex = compile(GLES30.GL_VERTEX_SHADER, vertexSource) ?: return 0
        val fragment = compile(
            GLES30.GL_FRAGMENT_SHADER, fragmentSource, reportError,
        ) ?: run {
            GLES30.glDeleteShader(vertex)
            return 0
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertex)
        GLES30.glAttachShader(program, fragment)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vertex)
        GLES30.glDeleteShader(fragment)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            Log.e(TAG, "Link failed: $log")
            if (reportError) lastShaderError = log
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compile(type: Int, source: String, reportError: Boolean = false): Int? {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            Log.e(TAG, "Compile failed: $log")
            if (reportError) lastShaderError = log
            GLES30.glDeleteShader(shader)
            return null
        }
        return shader
    }

    companion object {
        private const val TAG = "GlCompositor"

        fun argbToFloats(argb: Long): FloatArray = floatArrayOf(
            ((argb shr 16) and 0xFF) / 255f,
            ((argb shr 8) and 0xFF) / 255f,
            (argb and 0xFF) / 255f,
            ((argb shr 24) and 0xFF) / 255f,
        )

        /** Mirror of engine::layerMatrix (C++), column-major. */
        fun layerMatrix(
            scale: Float,
            rotationDeg: Float,
            canvasAspect: Float,
            offsetX: Float = 0f,
            offsetY: Float = 0f,
        ): FloatArray {
            val rad = Math.toRadians(rotationDeg.toDouble())
            val c = (cos(rad) * scale).toFloat()
            val s = (sin(rad) * scale).toFloat()
            val aspect = if (canvasAspect > 0f) canvasAspect else 1f
            return floatArrayOf(
                c, s * aspect, 0f, 0f,
                -s / aspect, c, 0f, 0f,
                0f, 0f, 1f, 0f,
                offsetX, offsetY, 0f, 1f,
            )
        }

        /** Mirror of engine::fitInside: letterbox multipliers. */
        fun fitInside(sourceAspect: Float, canvasAspect: Float): Pair<Float, Float> {
            if (sourceAspect <= 0f || canvasAspect <= 0f) return 1f to 1f
            return if (sourceAspect > canvasAspect) {
                1f to canvasAspect / sourceAspect
            } else {
                sourceAspect / canvasAspect to 1f
            }
        }

        fun createOesTexture(): Int {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR,
            )
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR,
            )
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE,
            )
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE,
            )
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            return ids[0]
        }
    }
}

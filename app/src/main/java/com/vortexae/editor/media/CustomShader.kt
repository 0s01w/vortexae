package com.vortexae.editor.media

import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES30
import java.io.File

/**
 * Custom GLSL fragment shaders: safety lint, header wrapping, storage
 * (Documents/VortexAE/Shaders/ *.glsl + .json metadata), and offscreen
 * compile-check with diagnostics. A shader that fails to compile never
 * crashes the preview — the compositor skips it (GPU fallback).
 */
object ShaderLint {
    const val MAX_CODE_BYTES = 64 * 1024

    val TEMPLATE = """
        // VortexAE custom effect
        // Uniforms: u_texture, u_resolution, u_time, u_params[8]
        // v_uv is 0..1 (origin bottom-left). Write fragColor.
        void main() {
            vec2 uv = v_uv;
            vec4 color = texture(u_texture, uv);
            float wave = sin((uv.x + uv.y) * 20.0 + u_time * 3.0) * 0.02 * u_params[0];
            color.rgb += wave;
            fragColor = color;
        }
    """.trimIndent()

    private val HEADER = """
        #version 300 es
        precision mediump float;
        in vec2 v_uv;
        out vec4 fragColor;
        uniform sampler2D u_texture;
        uniform vec2 u_resolution;
        uniform float u_time;
        uniform float u_params[8];
    """.trimIndent() + "\n"

    /** Returns a list of problems; empty = safe to compile. */
    fun check(code: String): List<String> {
        val problems = ArrayList<String>()
        if (code.isBlank()) problems.add("Shader code is empty")
        if (code.toByteArray().size > MAX_CODE_BYTES) {
            problems.add("Shader too large (max ${MAX_CODE_BYTES / 1024} KB)")
        }
        if (!code.contains("void main")) problems.add("Missing void main()")
        if (!code.contains("fragColor")) problems.add("Never writes fragColor")
        // Obvious GPU-hang patterns.
        val compact = code.replace(Regex("\\s+"), "")
        if (compact.contains("while(true)") || compact.contains("for(;;)") ||
            compact.contains("while(1)")
        ) {
            problems.add("Infinite loop (while(true)/for(;;)) is not allowed")
        }
        if (code.contains("#version") && !code.trimStart().startsWith("#version")) {
            problems.add("#version must be the first line")
        }
        return problems
    }

    /** Add the standard header when the user omitted it. */
    fun wrap(code: String): String =
        if (code.trimStart().startsWith("#version")) code else HEADER + code
}

data class CustomShaderMeta(
    val name: String,
    val author: String = "",
    val description: String = "",
)

/** On-disk custom shader library: <name>.glsl + <name>.json */
class ShaderStore(private val dir: File) {
    init { dir.mkdirs() }

    fun listNames(): List<String> =
        dir.listFiles { f -> f.extension == "glsl" }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            ?: emptyList()

    fun loadCode(name: String): String? {
        val file = File(dir, "${sanitize(name)}.glsl")
        return if (file.isFile) file.readText() else null
    }

    fun save(name: String, code: String, meta: CustomShaderMeta) {
        val safe = sanitize(name)
        File(dir, "$safe.glsl").writeText(code)
        File(dir, "$safe.json").writeText(
            "{\"name\": \"" + escape(meta.name) +
                "\", \"author\": \"" + escape(meta.author) +
                "\", \"description\": \"" + escape(meta.description) +
                "\", \"format\": \"vortexae-shader-1\"}\n"
        )
    }

    fun delete(name: String) {
        File(dir, "${sanitize(name)}.glsl").delete()
        File(dir, "${sanitize(name)}.json").delete()
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(60).ifBlank { "shader" }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")
}

/** LUT library: Documents/VortexAE/LUTs/ *.cube */
class LutStore(private val dir: File) {
    init { dir.mkdirs() }

    fun listNames(): List<String> =
        dir.listFiles { f -> f.extension.equals("cube", ignoreCase = true) }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            ?: emptyList()

    fun load(name: String): CubeLut? {
        val safe = name.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val file = File(dir, "$safe.cube")
        if (!file.isFile) return null
        return runCatching { CubeLut.parse(file.readText()) }.getOrNull()
    }

    fun save(lut: CubeLut): String {
        val safe = lut.title.replace(Regex("[^A-Za-z0-9_-]"), "_")
            .take(60).ifBlank { "lut" }
        File(dir, "$safe.cube").writeText(lut.toCubeText())
        return safe
    }
}

/**
 * Compile-check a fragment shader on a throwaway EGL pbuffer context.
 * Returns null on success, or the compiler log. Call off the main thread.
 */
object ShaderCompiler {
    fun checkCompile(code: String): String? {
        val lint = ShaderLint.check(code)
        if (lint.isNotEmpty()) return lint.joinToString("\n")
        var display = EGL14.EGL_NO_DISPLAY
        var context = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)
            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(
                    display, configAttribs, 0, configs, 0, 1, numConfigs, 0,
                ) || numConfigs[0] == 0 || configs[0] == null
            ) {
                return "EGL config nahi mila (compile check)"
            }
            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE,
            )
            context = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0,
            )
            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE,
            )
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttribs, 0)
            EGL14.eglMakeCurrent(display, surface, surface, context)

            val shader = GLES30.glCreateShader(GLES30.GL_FRAGMENT_SHADER)
            GLES30.glShaderSource(shader, ShaderLint.wrap(code))
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            if (status[0] == 0) log.ifBlank { "Compile failed (no log)" } else null
        } catch (e: Exception) {
            "Compile check failed: ${e.message}"
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    display, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
                )
                if (surface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(display, surface)
                }
                if (context != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(display, context)
                }
                // No eglTerminate: display is shared with preview.
            }
        }
    }
}

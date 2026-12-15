package com.vortexae.editor.model

import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class ViewMode(val label: String) {
    ACTIVE_CAMERA("Active Camera"),
    TOP("Top"),
    FRONT("Front"),
    SIDE("Side"),
}

enum class LightType { POINT, SPOT, AMBIENT }

data class Light3D(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Light",
    val type: LightType = LightType.POINT,
    val x: Float = 0.5f,
    val y: Float = -0.5f,
    val z: Float = -1f,
    val intensity: Float = 1f,
    val colorArgb: Long = 0xFFFFFFFF,
    /** Spot cone half-angle degrees. */
    val coneAngleDeg: Float = 45f,
    /** Spot direction (toward scene center by default). */
    val dirX: Float = 0f,
    val dirY: Float = 0f,
    val dirZ: Float = 1f,
    val castsShadow: Boolean = true,
)

data class Camera3D(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = -2.2f,
    val rotXDeg: Float = 0f,
    val rotYDeg: Float = 0f,
    val focalLengthMm: Float = 35f,
    /** Depth of field. */
    val dofEnabled: Boolean = false,
    val focusDistance: Float = 2.2f,
    val aperture: Float = 2.8f,
) {
    /** Vertical FOV from focal length (36mm full-frame height 24mm). */
    val fovYDeg: Float
        get() = (2.0 * kotlin.math.atan(12.0 / focalLengthMm) *
            180.0 / Math.PI).toFloat()
}

/** PBR material parameters for 3D models / extruded text. */
data class PbrMaterial(
    val baseColorArgb: Long = 0xFF4CC9F0,
    val metallic: Float = 0.1f,
    val roughness: Float = 0.4f,
    val emissiveArgb: Long = 0xFF000000,
)

/**
 * 3D math: column-major 4x4 matrices (OpenGL order), perspective camera,
 * orthographic multi-views, lighting + shadow approximation, DOF blur.
 * Pure functions — unit-tested.
 */
object Scene3D {

    fun identity(): FloatArray = FloatArray(16).also {
        it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f
    }

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0..3) {
            for (row in 0..3) {
                var sum = 0f
                for (k in 0..3) sum += a[k * 4 + row] * b[col * 4 + k]
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    fun translation(x: Float, y: Float, z: Float): FloatArray =
        identity().also { it[12] = x; it[13] = y; it[14] = z }

    fun scale(sx: Float, sy: Float, sz: Float): FloatArray =
        identity().also { it[0] = sx; it[5] = sy; it[10] = sz }

    fun rotationX(deg: Float): FloatArray {
        val rad = Math.toRadians(deg.toDouble())
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        return identity().also {
            it[5] = c; it[6] = s; it[9] = -s; it[10] = c
        }
    }

    fun rotationY(deg: Float): FloatArray {
        val rad = Math.toRadians(deg.toDouble())
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        return identity().also {
            it[0] = c; it[2] = -s; it[8] = s; it[10] = c
        }
    }

    fun rotationZ(deg: Float): FloatArray {
        val rad = Math.toRadians(deg.toDouble())
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        return identity().also {
            it[0] = c; it[1] = s; it[4] = -s; it[5] = c
        }
    }

    fun perspective(fovYDeg: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = (1.0 / tan(Math.toRadians(fovYDeg.toDouble()) / 2.0)).toFloat()
        val out = FloatArray(16)
        out[0] = f / aspect
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = 2f * far * near / (near - far)
        return out
    }

    fun orthographic(
        left: Float, right: Float, bottom: Float, top: Float,
        near: Float, far: Float,
    ): FloatArray {
        val out = identity()
        out[0] = 2f / (right - left)
        out[5] = 2f / (top - bottom)
        out[10] = -2f / (far - near)
        out[12] = -(right + left) / (right - left)
        out[13] = -(top + bottom) / (top - bottom)
        out[14] = -(far + near) / (far - near)
        return out
    }

    /** View matrix for the active camera (inverse of camera transform). */
    fun cameraView(camera: Camera3D): FloatArray {
        var view = rotationX(-camera.rotXDeg)
        view = multiply(view, rotationY(-camera.rotYDeg))
        // Editor space: camera sits at negative z looking toward +z.
        // GL space: camera at -camera.z looking toward -z.
        view = multiply(view, translation(-camera.x, camera.y, camera.z))
        return view
    }

    /** Projection+view for a view mode. Ortho views look along an axis. */
    fun viewProjection(
        mode: ViewMode,
        camera: Camera3D,
        aspect: Float,
    ): FloatArray = when (mode) {
        ViewMode.ACTIVE_CAMERA -> multiply(
            perspective(camera.fovYDeg, aspect, 0.05f, 50f),
            cameraView(camera),
        )
        ViewMode.FRONT -> orthographic(
            -aspect, aspect, -1f, 1f, -10f, 10f,
        )
        ViewMode.TOP -> multiply(
            orthographic(-aspect, aspect, -1f, 1f, -10f, 10f),
            rotationX(90f),
        )
        ViewMode.SIDE -> multiply(
            orthographic(-aspect, aspect, -1f, 1f, -10f, 10f),
            rotationY(90f),
        )
    }

    /**
     * Model matrix for a 3D layer. Layer space: x right, y down (editor),
     * z toward viewer; converted to GL space (y up) here.
     */
    fun layerModel(
        posX: Float, posY: Float, posZ: Float,
        rotXDeg: Float, rotYDeg: Float, rotZDeg: Float,
        scale: Float,
        aspect: Float,
    ): FloatArray {
        var model = translation(posX * 2f * aspect, -posY * 2f, posZ)
        model = multiply(model, rotationZ(-rotZDeg))
        model = multiply(model, rotationY(rotYDeg))
        model = multiply(model, rotationX(rotXDeg))
        model = multiply(model, scale(scale * aspect, scale, scale))
        return model
    }

    /** Full MVP for a 3D layer quad (unit quad -1..1 in shader). */
    fun layerMvp(
        mode: ViewMode,
        camera: Camera3D,
        aspect: Float,
        posX: Float, posY: Float, posZ: Float,
        rotXDeg: Float, rotYDeg: Float, rotZDeg: Float,
        scale: Float,
    ): FloatArray = multiply(
        viewProjection(mode, camera, aspect),
        layerModel(posX, posY, posZ, rotXDeg, rotYDeg, rotZDeg, scale, aspect),
    )

    /** Project a 3D point to NDC; returns (x, y, depth). */
    fun projectPoint(mvp: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        val cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]
        val cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]
        val cz = mvp[2] * x + mvp[6] * y + mvp[10] * z + mvp[14]
        val cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
        val w = if (cw == 0f) 1f else cw
        return floatArrayOf(cx / w, cy / w, cz / w)
    }

    /**
     * Lighting factor for a layer at (x,y,z) facing the camera (+normal
     * after rotX/rotY approximated by facing factor). Returns RGB multiplier
     * and shadow offset/strength from the strongest shadow-casting light.
     */
    data class Lighting(
        val r: Float, val g: Float, val b: Float,
        val shadowOffsetX: Float, val shadowOffsetY: Float,
        val shadowStrength: Float,
    )

    fun lightingAt(
        lights: List<Light3D>,
        x: Float, y: Float, z: Float,
        rotXDeg: Float, rotYDeg: Float,
    ): Lighting {
        if (lights.isEmpty()) return Lighting(1f, 1f, 1f, 0f, 0f, 0f)
        // Layer normal after rotation (starts facing camera: 0,0,-1 in
        // editor space where camera sits at negative z... use +z facing).
        val rx = Math.toRadians(rotXDeg.toDouble())
        val ry = Math.toRadians(rotYDeg.toDouble())
        var nx = (sin(ry) * cos(rx)).toFloat()
        var ny = (-sin(rx)).toFloat()
        var nz = (-cos(ry) * cos(rx)).toFloat() // front faces camera at -z
        val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        nx /= nLen; ny /= nLen; nz /= nLen

        var r = 0.08f; var g = 0.08f; var b = 0.08f
        var shadowX = 0f; var shadowY = 0f; var shadowStrength = 0f
        for (light in lights) {
            val lr = ((light.colorArgb shr 16) and 0xFF) / 255f
            val lg = ((light.colorArgb shr 8) and 0xFF) / 255f
            val lb = (light.colorArgb and 0xFF) / 255f
            when (light.type) {
                LightType.AMBIENT -> {
                    r += lr * light.intensity * 0.6f
                    g += lg * light.intensity * 0.6f
                    b += lb * light.intensity * 0.6f
                }
                LightType.POINT, LightType.SPOT -> {
                    var dx = light.x - x
                    var dy = light.y - y
                    var dz = light.z - z
                    val distance = sqrt(dx * dx + dy * dy + dz * dz)
                        .coerceAtLeast(0.05f)
                    dx /= distance; dy /= distance; dz /= distance
                    var attenuation = light.intensity / (1f + distance * distance * 0.6f)
                    if (light.type == LightType.SPOT) {
                        val dirLen = sqrt(
                            light.dirX * light.dirX + light.dirY * light.dirY +
                                light.dirZ * light.dirZ
                        ).coerceAtLeast(1e-6f)
                        val cosAngle = (-(dx * light.dirX + dy * light.dirY +
                            dz * light.dirZ) / dirLen)
                        val coneCos = cos(
                            Math.toRadians(light.coneAngleDeg.toDouble())
                        ).toFloat()
                        attenuation *= if (cosAngle > coneCos) {
                            ((cosAngle - coneCos) / (1f - coneCos)
                                .coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
                        } else 0f
                    }
                    val diffuse = (nx * dx + ny * dy + nz * dz)
                        .coerceIn(0f, 1f)
                    val contribution = attenuation * (0.25f + 0.75f * diffuse)
                    r += lr * contribution
                    g += lg * contribution
                    b += lb * contribution
                    if (light.castsShadow && contribution > shadowStrength) {
                        shadowStrength = (contribution * 0.55f).coerceIn(0f, 0.8f)
                        shadowX = -dx * 0.04f
                        shadowY = -dy * 0.04f
                    }
                }
            }
        }
        return Lighting(
            r.coerceIn(0f, 2f), g.coerceIn(0f, 2f), b.coerceIn(0f, 2f),
            shadowX, shadowY, shadowStrength,
        )
    }

    /**
     * DOF blur radius in UV units for a layer at [layerZ]: circle of
     * confusion grows with distance from focus plane and wider aperture.
     */
    fun dofBlur(camera: Camera3D, layerZ: Float): Float {
        if (!camera.dofEnabled) return 0f
        val distance = kotlin.math.abs(layerZ - camera.z)
        val defocus = kotlin.math.abs(distance - camera.focusDistance)
        val apertureFactor = (2.8f / camera.aperture.coerceAtLeast(0.7f))
        return (defocus * 0.012f * apertureFactor).coerceIn(0f, 0.03f)
    }
}

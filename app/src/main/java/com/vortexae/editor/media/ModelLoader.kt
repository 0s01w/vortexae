package com.vortexae.editor.media

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Local .obj / .glb 3D model loader. Produces interleaved vertices
 * (position xyz + normal xyz + uv) and triangle indices, normalized to
 * fit a unit cube centered at origin. Pure parsing — unit-tested.
 */
object ModelLoader {

    data class Mesh(
        /** Interleaved: x,y,z, nx,ny,nz, u,v per vertex. */
        val vertices: FloatArray,
        val indices: IntArray,
        val triangleCount: Int = indices.size / 3,
    )

    fun load(bytes: ByteArray, fileName: String): Mesh? = when {
        fileName.endsWith(".obj", ignoreCase = true) ->
            parseObj(bytes.decodeToString())
        fileName.endsWith(".glb", ignoreCase = true) -> parseGlb(bytes)
        else -> null
    }

    fun parseObj(text: String): Mesh? {
        val positions = ArrayList<FloatArray>()
        val normals = ArrayList<FloatArray>()
        val uvs = ArrayList<FloatArray>()
        val vertices = ArrayList<Float>()
        val indices = ArrayList<Int>()
        val vertexCache = HashMap<String, Int>()

        fun vertexIndex(spec: String): Int {
            vertexCache[spec]?.let { return it }
            val parts = spec.split("/")
            val posIndex = parts[0].toIntOrNull()?.let {
                if (it < 0) positions.size + it else it - 1
            } ?: return -1
            if (posIndex !in positions.indices) return -1
            val pos = positions[posIndex]
            val uv = parts.getOrNull(1)?.toIntOrNull()?.let {
                val idx = if (it < 0) uvs.size + it else it - 1
                uvs.getOrNull(idx)
            } ?: floatArrayOf(0f, 0f)
            val normal = parts.getOrNull(2)?.toIntOrNull()?.let {
                val idx = if (it < 0) normals.size + it else it - 1
                normals.getOrNull(idx)
            } ?: floatArrayOf(0f, 0f, 1f)
            val index = vertices.size / 8
            vertices.addAll(
                listOf(
                    pos[0], pos[1], pos[2],
                    normal[0], normal[1], normal[2],
                    uv[0], uv[1],
                )
            )
            vertexCache[spec] = index
            return index
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("v ") -> {
                    val p = line.split(Regex("\\s+"))
                    if (p.size >= 4) positions.add(
                        floatArrayOf(
                            p[1].toFloatOrNull() ?: 0f,
                            p[2].toFloatOrNull() ?: 0f,
                            p[3].toFloatOrNull() ?: 0f,
                        )
                    )
                }
                line.startsWith("vn ") -> {
                    val p = line.split(Regex("\\s+"))
                    if (p.size >= 4) normals.add(
                        floatArrayOf(
                            p[1].toFloatOrNull() ?: 0f,
                            p[2].toFloatOrNull() ?: 0f,
                            p[3].toFloatOrNull() ?: 1f,
                        )
                    )
                }
                line.startsWith("vt ") -> {
                    val p = line.split(Regex("\\s+"))
                    if (p.size >= 3) uvs.add(
                        floatArrayOf(
                            p[1].toFloatOrNull() ?: 0f,
                            p[2].toFloatOrNull() ?: 0f,
                        )
                    )
                }
                line.startsWith("f ") -> {
                    val specs = line.removePrefix("f ").trim()
                        .split(Regex("\\s+"))
                    if (specs.size >= 3) {
                        val faceIndices = specs.map { vertexIndex(it) }
                        if (faceIndices.all { it >= 0 }) {
                            // Fan triangulation for polygons.
                            for (i in 1 until faceIndices.size - 1) {
                                indices.add(faceIndices[0])
                                indices.add(faceIndices[i])
                                indices.add(faceIndices[i + 1])
                            }
                        }
                    }
                }
            }
        }
        if (indices.isEmpty()) return null
        return normalize(Mesh(vertices.toFloatArray(), indices.toIntArray()))
    }

    /**
     * Minimal glTF binary parser: first mesh primitive, POSITION/NORMAL/
     * TEXCOORD_0 accessors + indices from the BIN chunk.
     */
    fun parseGlb(bytes: ByteArray): Mesh? {
        if (bytes.size < 20) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.getInt(0) != 0x46546C67) return null // "glTF"
        var offset = 12
        var json: String? = null
        var bin: ByteArray? = null
        while (offset + 8 <= bytes.size) {
            val chunkLength = buffer.getInt(offset)
            val chunkType = buffer.getInt(offset + 4)
            val chunkStart = offset + 8
            if (chunkStart + chunkLength > bytes.size) break
            when (chunkType) {
                0x4E4F534A -> json = bytes.decodeToString(
                    chunkStart, chunkStart + chunkLength,
                ) // JSON
                0x004E4942 -> bin = bytes.copyOfRange(
                    chunkStart, chunkStart + chunkLength,
                ) // BIN
            }
            offset = chunkStart + chunkLength
        }
        val jsonText = json ?: return null
        val binData = bin ?: return null

        // Tiny targeted extraction (no full JSON parser needed for the
        // accessor/bufferView tables we use).
        fun intListAfter(key: String): List<Int> {
            val values = ArrayList<Int>()
            var searchFrom = 0
            while (true) {
                val at = jsonText.indexOf("\"$key\"", searchFrom)
                if (at < 0) break
                val colon = jsonText.indexOf(':', at)
                if (colon < 0) break
                val match = Regex("-?\\d+").find(jsonText, colon)
                if (match != null) values.add(match.value.toInt())
                searchFrom = at + key.length + 2
            }
            return values
        }
        // Accessors in order; find POSITION/NORMAL/TEXCOORD_0/indices ids.
        fun attributeAccessor(name: String): Int? {
            val at = jsonText.indexOf("\"$name\"")
            if (at < 0) return null
            val colon = jsonText.indexOf(':', at)
            return Regex("-?\\d+").find(jsonText, colon)?.value?.toIntOrNull()
        }
        val positionAccessor = attributeAccessor("POSITION") ?: return null
        val normalAccessor = attributeAccessor("NORMAL")
        val uvAccessor = attributeAccessor("TEXCOORD_0")
        val indicesAccessor = attributeAccessor("indices")

        // Parse accessors array objects.
        data class Accessor(
            val bufferView: Int, val byteOffset: Int,
            val componentType: Int, val count: Int, val type: String,
        )
        val accessors = ArrayList<Accessor>()
        val accessorsStart = jsonText.indexOf("\"accessors\"")
        if (accessorsStart < 0) return null
        val arrayStart = jsonText.indexOf('[', accessorsStart)
        var depth = 0
        var arrayEnd = arrayStart
        for (i in arrayStart until jsonText.length) {
            when (jsonText[i]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) {
                        arrayEnd = i
                        break
                    }
                }
            }
        }
        val accessorsJson = jsonText.substring(arrayStart, arrayEnd)
        for (obj in Regex("\\{[^{}]*\\}").findAll(accessorsJson)) {
            val text = obj.value
            fun field(name: String): Int? =
                Regex("\"$name\"\\s*:\\s*(-?\\d+)").find(text)
                    ?.groupValues?.get(1)?.toIntOrNull()
            val type = Regex("\"type\"\\s*:\\s*\"(\\w+)\"").find(text)
                ?.groupValues?.get(1) ?: "SCALAR"
            accessors.add(
                Accessor(
                    bufferView = field("bufferView") ?: 0,
                    byteOffset = field("byteOffset") ?: 0,
                    componentType = field("componentType") ?: 5126,
                    count = field("count") ?: 0,
                    type = type,
                )
            )
        }
        // Buffer views.
        data class BufferView(val byteOffset: Int, val byteLength: Int, val byteStride: Int)
        val bufferViews = ArrayList<BufferView>()
        val viewsStart = jsonText.indexOf("\"bufferViews\"")
        if (viewsStart >= 0) {
            val start = jsonText.indexOf('[', viewsStart)
            var d = 0
            var end = start
            for (i in start until jsonText.length) {
                when (jsonText[i]) {
                    '[' -> d++
                    ']' -> {
                        d--
                        if (d == 0) {
                            end = i
                            break
                        }
                    }
                }
            }
            for (obj in Regex("\\{[^{}]*\\}").findAll(
                jsonText.substring(start, end)
            )) {
                val text = obj.value
                fun field(name: String): Int? =
                    Regex("\"$name\"\\s*:\\s*(-?\\d+)").find(text)
                        ?.groupValues?.get(1)?.toIntOrNull()
                bufferViews.add(
                    BufferView(
                        field("byteOffset") ?: 0,
                        field("byteLength") ?: 0,
                        field("byteStride") ?: 0,
                    )
                )
            }
        }

        fun readFloats(accessorIndex: Int?, components: Int): FloatArray? {
            if (accessorIndex == null) return null
            val accessor = accessors.getOrNull(accessorIndex) ?: return null
            val view = bufferViews.getOrNull(accessor.bufferView) ?: return null
            val binBuffer = ByteBuffer.wrap(binData).order(ByteOrder.LITTLE_ENDIAN)
            val stride = if (view.byteStride > 0) view.byteStride
            else components * 4
            val out = FloatArray(accessor.count * components)
            for (i in 0 until accessor.count) {
                for (c in 0 until components) {
                    val pos = view.byteOffset + accessor.byteOffset +
                        i * stride + c * 4
                    out[i * components + c] =
                        if (pos + 4 <= binData.size) binBuffer.getFloat(pos)
                        else 0f
                }
            }
            return out
        }

        val positions = readFloats(positionAccessor, 3) ?: return null
        val vertexCount = positions.size / 3
        val normals = readFloats(normalAccessor, 3)
        val uvs = readFloats(uvAccessor, 2)
        val vertices = FloatArray(vertexCount * 8)
        for (i in 0 until vertexCount) {
            vertices[i * 8] = positions[i * 3]
            vertices[i * 8 + 1] = positions[i * 3 + 1]
            vertices[i * 8 + 2] = positions[i * 3 + 2]
            vertices[i * 8 + 3] = normals?.getOrNull(i * 3) ?: 0f
            vertices[i * 8 + 4] = normals?.getOrNull(i * 3 + 1) ?: 0f
            vertices[i * 8 + 5] = normals?.getOrNull(i * 3 + 2) ?: 1f
            vertices[i * 8 + 6] = uvs?.getOrNull(i * 2) ?: 0f
            vertices[i * 8 + 7] = uvs?.getOrNull(i * 2 + 1) ?: 0f
        }
        val indices: IntArray = if (indicesAccessor != null) {
            val accessor = accessors.getOrNull(indicesAccessor)
            val view = accessor?.let { bufferViews.getOrNull(it.bufferView) }
            if (accessor != null && view != null) {
                val binBuffer = ByteBuffer.wrap(binData)
                    .order(ByteOrder.LITTLE_ENDIAN)
                IntArray(accessor.count) { i ->
                    val pos = view.byteOffset + accessor.byteOffset +
                        i * when (accessor.componentType) {
                            5125 -> 4
                            5123 -> 2
                            else -> 1
                        }
                    when (accessor.componentType) {
                        5125 -> if (pos + 4 <= binData.size) {
                            binBuffer.getInt(pos)
                        } else 0
                        5123 -> if (pos + 2 <= binData.size) {
                            binBuffer.getShort(pos).toInt() and 0xFFFF
                        } else 0
                        else -> if (pos < binData.size) {
                            binData[pos].toInt() and 0xFF
                        } else 0
                    }
                }
            } else IntArray(vertexCount) { it }
        } else {
            IntArray(vertexCount) { it }
        }
        if (indices.isEmpty()) return null
        return normalize(Mesh(vertices, indices))
    }

    /** Center + scale mesh into a unit cube. */
    fun normalize(mesh: Mesh): Mesh {
        if (mesh.vertices.isEmpty()) return mesh
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (i in mesh.vertices.indices step 8) {
            minX = minOf(minX, mesh.vertices[i])
            maxX = maxOf(maxX, mesh.vertices[i])
            minY = minOf(minY, mesh.vertices[i + 1])
            maxY = maxOf(maxY, mesh.vertices[i + 1])
            minZ = minOf(minZ, mesh.vertices[i + 2])
            maxZ = maxOf(maxZ, mesh.vertices[i + 2])
        }
        val centerX = (minX + maxX) / 2f
        val centerY = (minY + maxY) / 2f
        val centerZ = (minZ + maxZ) / 2f
        val extent = maxOf(maxX - minX, maxY - minY, maxZ - minZ)
            .coerceAtLeast(1e-6f)
        val scale = 1.6f / extent
        val out = mesh.vertices.copyOf()
        for (i in out.indices step 8) {
            out[i] = (out[i] - centerX) * scale
            out[i + 1] = (out[i + 1] - centerY) * scale
            out[i + 2] = (out[i + 2] - centerZ) * scale
        }
        return Mesh(out, mesh.indices)
    }

    /**
     * Extruded text mesh: front/back quads + side walls from a text alpha
     * mask grid (sampled cells become boxes merged as quads per cell run).
     * [alpha] row-major 0..255, [cols]x[rows].
     */
    fun extrudedTextMesh(
        alpha: IntArray,
        cols: Int,
        rows: Int,
        depth: Float,
    ): Mesh {
        val vertices = ArrayList<Float>()
        val indices = ArrayList<Int>()
        fun quad(
            corners: Array<FloatArray>,
            normal: FloatArray,
        ) {
            val base = vertices.size / 8
            for ((index, corner) in corners.withIndex()) {
                vertices.addAll(
                    listOf(
                        corner[0], corner[1], corner[2],
                        normal[0], normal[1], normal[2],
                        if (index == 1 || index == 2) 1f else 0f,
                        if (index >= 2) 1f else 0f,
                    )
                )
            }
            indices.addAll(listOf(base, base + 1, base + 2, base, base + 2, base + 3))
        }
        val cellW = 1.6f / cols
        val cellH = (1.6f * rows / cols) / rows
        val halfDepth = depth / 2f
        fun filled(col: Int, row: Int): Boolean =
            col in 0 until cols && row in 0 until rows &&
                alpha[row * cols + col] > 96
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                if (!filled(col, row)) continue
                val x0 = -0.8f + col * cellW
                val x1 = x0 + cellW
                val y1 = (rows * cellH) / 2f - row * cellH
                val y0 = y1 - cellH
                // Front (+z) and back (-z)
                quad(
                    arrayOf(
                        floatArrayOf(x0, y0, halfDepth),
                        floatArrayOf(x1, y0, halfDepth),
                        floatArrayOf(x1, y1, halfDepth),
                        floatArrayOf(x0, y1, halfDepth),
                    ),
                    floatArrayOf(0f, 0f, 1f),
                )
                quad(
                    arrayOf(
                        floatArrayOf(x1, y0, -halfDepth),
                        floatArrayOf(x0, y0, -halfDepth),
                        floatArrayOf(x0, y1, -halfDepth),
                        floatArrayOf(x1, y1, -halfDepth),
                    ),
                    floatArrayOf(0f, 0f, -1f),
                )
                // Side walls where neighbor empty
                if (!filled(col - 1, row)) quad(
                    arrayOf(
                        floatArrayOf(x0, y0, -halfDepth),
                        floatArrayOf(x0, y0, halfDepth),
                        floatArrayOf(x0, y1, halfDepth),
                        floatArrayOf(x0, y1, -halfDepth),
                    ),
                    floatArrayOf(-1f, 0f, 0f),
                )
                if (!filled(col + 1, row)) quad(
                    arrayOf(
                        floatArrayOf(x1, y0, halfDepth),
                        floatArrayOf(x1, y0, -halfDepth),
                        floatArrayOf(x1, y1, -halfDepth),
                        floatArrayOf(x1, y1, halfDepth),
                    ),
                    floatArrayOf(1f, 0f, 0f),
                )
                if (!filled(col, row - 1)) quad(
                    arrayOf(
                        floatArrayOf(x0, y1, halfDepth),
                        floatArrayOf(x1, y1, halfDepth),
                        floatArrayOf(x1, y1, -halfDepth),
                        floatArrayOf(x0, y1, -halfDepth),
                    ),
                    floatArrayOf(0f, 1f, 0f),
                )
                if (!filled(col, row + 1)) quad(
                    arrayOf(
                        floatArrayOf(x0, y0, -halfDepth),
                        floatArrayOf(x1, y0, -halfDepth),
                        floatArrayOf(x1, y0, halfDepth),
                        floatArrayOf(x0, y0, halfDepth),
                    ),
                    floatArrayOf(0f, -1f, 0f),
                )
            }
        }
        return Mesh(vertices.toFloatArray(), indices.toIntArray())
    }
}

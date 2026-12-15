package com.vortexae.editor.media

/**
 * .cube 3D LUT parser/exporter (Adobe/IRIDAS cube format).
 * Data order: red varies fastest, then green, then blue.
 */
data class CubeLut(
    val title: String,
    val size: Int,
    /** RGB triplets, size^3 entries, values 0..1. */
    val data: FloatArray,
) {
    fun toCubeText(): String = buildString {
        appendLine("TITLE \"${title.replace("\"", "'")}\"")
        appendLine("LUT_3D_SIZE $size")
        appendLine("DOMAIN_MIN 0.0 0.0 0.0")
        appendLine("DOMAIN_MAX 1.0 1.0 1.0")
        var i = 0
        while (i < data.size) {
            appendLine(
                "%.6f %.6f %.6f".format(data[i], data[i + 1], data[i + 2])
            )
            i += 3
        }
    }

    companion object {
        fun identity(size: Int = 17, title: String = "VortexAE Identity"): CubeLut {
            val data = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) {
                for (g in 0 until size) {
                    for (r in 0 until size) {
                        data[i++] = r.toFloat() / (size - 1)
                        data[i++] = g.toFloat() / (size - 1)
                        data[i++] = b.toFloat() / (size - 1)
                    }
                }
            }
            return CubeLut(title, size, data)
        }

        /** Parse .cube text. Throws IllegalArgumentException with reason. */
        fun parse(text: String): CubeLut {
            var title = "Imported LUT"
            var size = -1
            val values = ArrayList<Float>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                when {
                    line.startsWith("TITLE", ignoreCase = true) -> {
                        title = line.substringAfter('"', "")
                            .substringBefore('"', title)
                            .ifBlank { title }
                    }
                    line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                        size = line.split(Regex("\\s+")).lastOrNull()?.toIntOrNull()
                            ?: throw IllegalArgumentException("Bad LUT_3D_SIZE line")
                    }
                    line.startsWith("LUT_1D", ignoreCase = true) ->
                        throw IllegalArgumentException("1D LUTs are not supported, use 3D .cube")
                    line.startsWith("DOMAIN", ignoreCase = true) -> Unit
                    else -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 3) {
                            for (p in 0..2) {
                                values.add(
                                    parts[p].toFloatOrNull()
                                        ?: throw IllegalArgumentException(
                                            "Bad LUT value: ${parts[p]}"
                                        )
                                )
                            }
                        }
                    }
                }
            }
            if (size < 2) throw IllegalArgumentException("Missing LUT_3D_SIZE")
            val expected = size * size * size * 3
            if (values.size < expected) {
                throw IllegalArgumentException(
                    "LUT data incomplete: ${values.size / 3} entries, expected ${size * size * size}"
                )
            }
            return CubeLut(title, size, values.take(expected).toFloatArray())
        }
    }

    override fun equals(other: Any?): Boolean =
        other is CubeLut && title == other.title && size == other.size &&
            data.contentEquals(other.data)

    override fun hashCode(): Int =
        31 * (31 * title.hashCode() + size) + data.contentHashCode()
}

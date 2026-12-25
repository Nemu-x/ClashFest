package com.github.kr328.clash.design.icon

import java.io.ByteArrayOutputStream

/** What a proxy group's `icon` asks for. */
internal sealed class GroupIcon {
    data class Remote(val url: String) : GroupIcon()

    /** `data:image/…`; [payload] is base64 or percent-encoded text. */
    data class Inline(val base64: Boolean, val payload: String) : GroupIcon()

    data class Text(val text: String) : GroupIcon()

    companion object {
        private const val MAX_URL_CHARS = 4096
        /** Code points: enough for a joined emoji (family, flag) or a short label. */
        private const val MAX_TEXT_LENGTH = 12
        private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

        /** null: nothing to show — empty, an unsupported scheme, or not an icon at all. */
        fun parse(raw: String?): GroupIcon? {
            val s = raw?.trim().orEmpty()
            return when {
                s.isEmpty() -> null
                s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true) ->
                    Remote(s).takeIf { s.length <= MAX_URL_CHARS }
                s.startsWith("data:", ignoreCase = true) -> parseData(s)
                SCHEME.containsMatchIn(s) || s.any { it.isISOControl() } -> null
                s.codePointCount(0, s.length) > MAX_TEXT_LENGTH -> null
                else -> Text(s)
            }
        }

        private fun parseData(s: String): Inline? {
            val comma = s.indexOf(',')
            if (comma < 0) return null
            val meta = s.substring("data:".length, comma).split(';').map { it.trim().lowercase() }
            if (!meta.first().startsWith("image/")) return null
            return Inline("base64" in meta.drop(1), s.substring(comma + 1))
        }
    }
}

/** Percent-decoding as a URI has it: `+` stays a plus, a broken escape stays as written. */
internal fun percentDecode(s: String): ByteArray {
    val bytes = s.toByteArray()
    val out = ByteArrayOutputStream(bytes.size)
    var i = 0
    while (i < bytes.size) {
        if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) {
            val hi = Character.digit(bytes[i + 1].toInt().toChar(), 16)
            val lo = Character.digit(bytes[i + 2].toInt().toChar(), 16)
            if (hi >= 0 && lo >= 0) {
                out.write(hi * 16 + lo)
                i += 3
                continue
            }
        }
        out.write(bytes[i].toInt())
        i++
    }
    return out.toByteArray()
}

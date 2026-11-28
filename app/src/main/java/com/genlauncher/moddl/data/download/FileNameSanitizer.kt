package com.genlauncher.moddl.data.download

import java.net.URLDecoder

/**
 * `Content-Disposition` is attacker-influenceable (it comes from whatever host the mod's
 * `SimpleDownloadLink` points to), so the filename we pull out of it has to be decoded correctly
 * and never trusted as a raw path. Two independent jobs: parse the header per RFC 6266 (preferring
 * the RFC 5987 `filename*=` form), then sanitize whatever we got before it's used as a SAF file name.
 */
object FileNameSanitizer {

    /** Extracts a filename from a `Content-Disposition` header value, or null if there isn't one. */
    fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null

        val params = header.split(';').drop(1).map { it.trim() }

        // RFC 6266 S4.2: filename* takes priority over filename when both are present.
        val extended = params.firstOrNull { it.startsWith("filename*", ignoreCase = true) }
        if (extended != null) {
            val value = extended.substringAfter('=', "").trim().trim('"')
            // Form: charset'lang'percent-encoded-value, e.g. UTF-8''My%20Mod.zip
            val parts = value.split('\'', limit = 3)
            val encoded = if (parts.size == 3) parts[2] else value
            val charset = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "UTF-8"
            return runCatching { URLDecoder.decode(encoded, charset) }.getOrNull()
        }

        val plain = params.firstOrNull { it.startsWith("filename=", ignoreCase = true) }
            ?: return null
        return plain.substringAfter('=', "").trim().trim('"').ifBlank { null }
    }

    /**
     * Strips anything that could turn a server-supplied name into a path escape (`..`, path
     * separators, absolute paths, control/null characters) and returns a plain leaf file name
     * safe to hand to `DocumentFile.createFile`. Falls back to [fallback] if nothing usable is left.
     */
    fun sanitize(rawName: String, fallback: String = "download.bin"): String {
        var name = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .filter { it.code >= 0x20 && it != '\u007F' } // drop control chars incl. NUL
            .trim()

        // Collapse any remaining ".."/"." components a weird encoding might have smuggled through.
        name = name.replace(Regex("\\.{2,}"), ".")

        name = name.trim('.', ' ')

        return name.ifBlank { fallback }
    }

    /** Convenience: parse + sanitize in one call, with a fallback derived from the URL itself. */
    fun resolveFileName(contentDisposition: String?, url: String): String {
        val fromHeader = parseContentDisposition(contentDisposition)
        val fallback = url.substringAfterLast('/').substringBefore('?').ifBlank { "download.bin" }
        return sanitize(fromHeader ?: fallback, fallback = sanitize(fallback))
    }
}

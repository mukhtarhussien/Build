package com.genlauncher.moddl.data.download

import android.content.ContentResolver
import android.net.Uri
import java.security.MessageDigest

/**
 * Mirrors GenLauncherNet/Utility/MD5ChecksumCalculator.cs. The original reads the whole file into
 * memory; we stream it instead (SAF files can be large and we don't want an OOM on a phone), but
 * the resulting hex digest is identical in format (upper/lower doesn't matter -- comparisons
 * upstream are case-insensitive).
 */
object Md5 {
    /** Extensions the original S3Updater actually checksums -- everything else is trusted on byte count alone. */
    val CHECKSUMMED_EXTENSIONS = setOf(
        "w3d", "big", "bik", "gib", "dds", "tga", "ini", "scb", "wnd", "csf", "str",
    )

    fun shouldChecksum(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return ext in CHECKSUMMED_EXTENSIONS
    }

    /**
     * An S3/MinIO ETag is only ever equal to the object's MD5 for a plain (non-multipart) upload:
     * a 32-char lowercase/uppercase hex string. A multipart upload's ETag looks like
     * `"<hex>-<partCount>"` and is the MD5 of the *concatenated part MD5s*, not of the file
     * contents -- comparing that against a freshly computed whole-file MD5 would always fail (or
     * worse, could coincidentally look comparable after naive dash-stripping). Only compare when
     * the ETag is in the plain form; otherwise there is nothing meaningful to verify against and
     * the download is trusted on byte count alone, same as any non-checksummed extension.
     */
    fun isComparableToMd5(eTag: String): Boolean = Regex("^[0-9a-fA-F]{32}$").matches(eTag.trim('"'))

    fun hex(resolver: ContentResolver, uri: Uri): String {
        val digest = MessageDigest.getInstance("MD5")
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

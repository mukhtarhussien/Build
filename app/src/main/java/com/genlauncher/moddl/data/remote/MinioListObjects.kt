package com.genlauncher.moddl.data.remote

import com.genlauncher.moddl.data.model.ModFileInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Hand-rolled replacement for the Minio .NET SDK's `ListObjectsAsync`, used by the original client
 * in GenLauncherNet/S3StorageHandler.cs to enumerate a mod version's files before downloading.
 *
 * The real client falls back to a shared, publicly-committed read-only key pair
 * (GenInsavePKey/GenInsaveSKey in the upstream source) whenever a mod's manifest doesn't supply
 * its own S3HostPublicKey/S3HostSecretKey -- see the reverse-engineering report for why that is
 * safe to reuse here: it's a published credential for a public mod-distribution bucket, not a
 * secret we are newly exposing.
 */
object GenLauncherDefaultS3Credentials {
    const val ACCESS_KEY = "S58TYR9ISEZV8PBP8QG1"
    const val SECRET_KEY = "b2RU1oqVU5toJRnb4gODrXX8sBSgoLcHRX6qPWxj"
}

class MinioListObjectsClient(
    private val client: OkHttpClient = OkHttpClient(),
) {
    /**
     * Lists every object under {bucket}/{prefix}/ via the S3 `ListObjectsV2` REST API, signed with
     * AWS Signature Version 4 (what MinIO expects). [hostAndPort] is the manifest's raw
     * `S3HostLink` field, e.g. "gen.insave.ovh:9000".
     */
    suspend fun listObjects(
        hostAndPort: String,
        bucket: String,
        prefix: String,
        accessKey: String,
        secretKey: String,
        useHttps: Boolean = true,
    ): List<ModFileInfo> = withContext(Dispatchers.IO) {
        val host = hostAndPort.substringBefore(':')
        val scheme = if (useHttps) "https" else "http"
        val normalizedPrefix = prefix.trimEnd('/') + "/"
        val encodedPrefix = urlEncode(normalizedPrefix)

        val region = "us-east-1" // MinIO ignores the region but SigV4 requires one to be present
        val amzDate = amzDateNow()
        val dateStamp = amzDate.substring(0, 8)

        val canonicalQuery = "list-type=2&prefix=$encodedPrefix"
        val canonicalUri = "/$bucket"
        val payloadHash = sha256Hex(ByteArray(0))

        val canonicalHeaders = "host:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amzDate\n"
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"

        val canonicalRequest = listOf(
            "GET", canonicalUri, canonicalQuery, canonicalHeaders, signedHeaders, payloadHash,
        ).joinToString("\n")

        val credentialScope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256", amzDate, credentialScope, sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)),
        ).joinToString("\n")

        val signingKey = deriveSigningKey(secretKey, dateStamp, region, "s3")
        val signature = hmacHex(signingKey, stringToSign)

        val authorization = "AWS4-HMAC-SHA256 Credential=$accessKey/$credentialScope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        val url = "$scheme://$host$canonicalUri?$canonicalQuery"
        val request = Request.Builder()
            .url(url)
            .header("x-amz-date", amzDate)
            .header("x-amz-content-sha256", payloadHash)
            .header("Authorization", authorization)
            .build()

        val xml = client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("ListObjectsV2 failed: HTTP ${resp.code} for $url\n${resp.body?.string()}")
            }
            resp.body?.string() ?: throw IOException("Empty ListObjectsV2 response")
        }

        parseListObjectsV2(xml, normalizedPrefix)
    }

    private fun parseListObjectsV2(xml: String, stripPrefix: String): List<ModFileInfo> {
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }.newDocumentBuilder().parse(xml.byteInputStream())

        val contents = doc.getElementsByTagName("Contents")
        val result = mutableListOf<ModFileInfo>()
        for (i in 0 until contents.length) {
            val el = contents.item(i) as Element
            val key = el.textOf("Key") ?: continue
            val size = el.textOf("Size")?.toLongOrNull() ?: 0L
            val etag = el.textOf("ETag")?.trim('"') ?: ""
            // Mirrors S3StorageHandler.cs: filenames are relative to the version folder.
            val relativeName = if (key.startsWith(stripPrefix)) key.removePrefix(stripPrefix) else key
            if (relativeName.isBlank()) continue
            result += ModFileInfo(fileName = relativeName, eTag = etag, size = size)
        }
        return result
    }

    private fun Element.textOf(tag: String): String? {
        val nodes = getElementsByTagName(tag)
        if (nodes.length == 0) return null
        return nodes.item(0).textContent
    }

    /**
     * AWS SigV4 canonicalization requires every character outside the unreserved set
     * (A-Z a-z 0-9 - _ . ~) to stay percent-encoded in a query *value*, including '/'. This is
     * different from encoding a URI *path* segment, where '/' is a separator and is kept literal
     * -- a distinction a previous version of this function got backwards (it un-escaped `%2F`
     * back to a literal '/' before using the result in the query string), which meant the
     * client's canonical request didn't match what any spec-compliant S3/MinIO server recomputes
     * for verification -- i.e. every `prefix` here always has a trailing '/', so every listing
     * call always failed with a bad signature. Keep '/' percent-encoded as %2F; only collapse the
     * '+'-for-space quirk that `URLEncoder` applies (RFC 3986 wants %20, not '+').
     */
    private fun urlEncode(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun amzDateNow(): String {
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }

    private fun hmacHex(key: ByteArray, data: String): String = hmacSha256(key, data).toHex()

    private fun deriveSigningKey(secretKey: String, dateStamp: String, region: String, service: String): ByteArray {
        val kDate = hmacSha256("AWS4$secretKey".toByteArray(Charsets.UTF_8), dateStamp)
        val kRegion = hmacSha256(kDate, region)
        val kService = hmacSha256(kRegion, service)
        return hmacSha256(kService, "aws4_request")
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

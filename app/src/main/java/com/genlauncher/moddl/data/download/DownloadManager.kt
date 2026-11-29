package com.genlauncher.moddl.data.download

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.genlauncher.moddl.data.model.ModFileInfo
import com.genlauncher.moddl.data.model.ModManifest
import com.genlauncher.moddl.data.remote.GenLauncherDefaultS3Credentials
import com.genlauncher.moddl.data.remote.MinioListObjectsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class DownloadEvent {
    data class Progress(
        val currentFile: String,
        val bytesRead: Long,
        val totalBytes: Long?,
        val filesDone: Int,
        val filesTotal: Int,
    ) : DownloadEvent()

    data class ChecksumRetry(val fileName: String) : DownloadEvent()
    data class Done(val destinationFolderName: String) : DownloadEvent()
    data class Failed(val message: String) : DownloadEvent()
}

/**
 * Faithful re-implementation of GenLauncherNet/Updaters/{HttpSingleFileUpdater,S3Updater}.cs,
 * adapted for Android scoped storage: files land under a user-chosen SAF tree instead of a fixed
 * game-install folder, and there is no archive auto-extraction (out of scope for a mod *browser*;
 * see the reverse-engineering report).
 *
 * Both paths:
 *  - resume with an open-ended `Range: bytes=<alreadyWritten>-` request against whatever partial
 *    file is already on disk, but never *trust* that blindly: the response is validated (206 with
 *    a matching `Content-Range` start = safe to append; 200, or a 206 at a different offset = the
 *    server isn't honoring our resume request, so we overwrite from byte 0 instead of corrupting
 *    the file by appending onto the wrong place) -- see [resolveResumeStart];
 *  - report progress via a cold [Flow] so the caller (a ViewModel / foreground Service) can drive
 *    a notification and a progress bar from the same stream;
 *  - are cancelled the normal coroutine way (cancel the collecting job) -- no cancellation flag
 *    needed since OkHttp calls are interrupted on coroutine cancellation when run with
 *    Dispatchers.IO via `use { }` blocks.
 */
class DownloadManager(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        // A number of hosts these downloads actually hit in practice (OneDrive, and some
        // self-hosted MinIO instances fronted by nginx with anti-scraping rules) reject
        // requests whose User-Agent isn't a recognizable browser -- OkHttp's default
        // ("okhttp/4.x") gets blocked outright, often with a plain 403 that never even reaches
        // the real backend (a generic nginx error page rather than a MinIO/S3 XML error, for
        // instance, is a strong sign the block happened at the proxy, not the application).
        // This has nothing to do with request *signing* (User-Agent isn't part of the SigV4
        // signed headers, so adding it doesn't invalidate the S3 listing signature) -- it's
        // purely about not looking like a bot to the server.
        .addInterceptor { chain ->
            val withUa = chain.request().newBuilder()
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36",
                )
                .build()
            chain.proceed(withUa)
        }
        .build(),
    private val minio: MinioListObjectsClient = MinioListObjectsClient(client),
) {
    /**
     * @param destinationTree a SAF tree Uri the user picked via ACTION_OPEN_DOCUMENT_TREE
     *   (Android Compatibility requirement: never the game install directory).
     * @param modFolderName subfolder name under [destinationTree] this version's files go into,
     *   e.g. "Rise Of The Reds/1.87".
     */
    fun download(
        manifest: ModManifest,
        destinationTree: Uri,
        modFolderName: String,
    ): Flow<DownloadEvent> = flow {
        val root = DocumentFile.fromTreeUri(context, destinationTree)
            ?: throw IOException("Selected folder is not accessible")
        val destDir = getOrCreateDir(root, modFolderName)

        if (manifest.usesS3Backend) {
            downloadFromS3(manifest, destDir)
        } else {
            downloadSingleFile(manifest, destDir)
        }

        emit(DownloadEvent.Done(modFolderName))
    }.flowOn(Dispatchers.IO)

    // ---------------------------------------------------------------- Path A: direct file ----

    private suspend fun kotlinx.coroutines.flow.FlowCollector<DownloadEvent>.downloadSingleFile(
        manifest: ModManifest,
        destDir: DocumentFile,
    ) {
        val link = manifest.simpleDownloadLink
            ?: throw IOException("No SimpleDownloadLink and no S3 backend on this manifest")
        val url = DownloadLinkParser.parseDownloadLink(link)

        // Mirror HttpSingleFileUpdater.GetFileInfo(), but probe with HEAD first so we don't open a
        // response body at all just to read headers; most direct-download hosts (Dropbox, OneDrive,
        // a plain static file) support it. Falls back to a bodiless GET for the rare host that
        // rejects HEAD (405/501/etc. or a transport error).
        val headResp = runCatching {
            client.newCall(Request.Builder().url(url).head().build()).execute()
        }.getOrNull()

        val probeResp = if (headResp != null && headResp.isSuccessful) {
            headResp
        } else {
            headResp?.close()
            client.newCall(Request.Builder().url(url).build()).execute()
        }

        probeResp.use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching $url")
            val contentType = resp.header("Content-Type")
            val disposition = resp.header("Content-Disposition")
            if (disposition == null && contentType != null &&
                contentType != "application/zip" && contentType != "application/octet-stream"
            ) {
                throw IOException(
                    "Download link is incorrect, please contact the modification creator and try again later.",
                )
            }

            val fileName = FileNameSanitizer.resolveFileName(disposition, url)
            val totalFromProbe = resp.header("Content-Length")?.toLongOrNull()

            val existing = destDir.findFile(fileName)
            val alreadyWritten = existing?.length() ?: 0L

            if (totalFromProbe != null && alreadyWritten >= totalFromProbe && totalFromProbe > 0) {
                return // already fully downloaded
            }

            val target = existing ?: destDir.createFile("application/octet-stream", fileName)
                ?: throw IOException("Could not create $fileName in the selected folder")

            val requestedRange = alreadyWritten > 0
            val request = Request.Builder().url(url)
                .apply { if (requestedRange) header("Range", "bytes=$alreadyWritten-") }
                .build()

            client.newCall(request).execute().use { rangedResp ->
                if (rangedResp.code != 200 && rangedResp.code != 206) {
                    throw IOException("HTTP ${rangedResp.code} downloading $fileName")
                }

                val (effectiveStart, overwrite) =
                    resolveResumeStart(requestedRange, alreadyWritten, rangedResp)

                val total = (rangedResp.header("Content-Length")?.toLongOrNull())
                    ?.let { it + effectiveStart }
                    ?: totalFromProbe

                val appendMode = if (effectiveStart > 0 && !overwrite) "wa" else "w"
                val out = context.contentResolver.openOutputStream(target.uri, appendMode)
                    ?: throw IOException("Could not open $fileName for writing")

                var written = effectiveStart
                out.use { sink ->
                    rangedResp.body?.byteStream()?.use { source ->
                        val buffer = ByteArray(8 * 1024)
                        var sinceLastEmit = 0
                        while (true) {
                            val read = source.read(buffer)
                            if (read <= 0) break
                            sink.write(buffer, 0, read)
                            written += read
                            sinceLastEmit++
                            if (sinceLastEmit >= 10) {
                                sinceLastEmit = 0
                                emit(DownloadEvent.Progress(fileName, written, total, 0, 1))
                            }
                        }
                    }
                }
                emit(DownloadEvent.Progress(fileName, written, total, 1, 1))
            }
        }
    }

    // --------------------------------------------------------------------- Path B: S3/MinIO ---

    private suspend fun kotlinx.coroutines.flow.FlowCollector<DownloadEvent>.downloadFromS3(
        manifest: ModManifest,
        destDir: DocumentFile,
    ) {
        val host = manifest.s3HostLink ?: throw IOException("Manifest has no S3HostLink")
        val bucket = manifest.s3BucketName ?: throw IOException("Manifest has no S3BucketName")
        val folder = manifest.s3FolderName ?: throw IOException("Manifest has no S3FolderName")

        val accessKey = manifest.s3HostPublicKey?.ifBlank { null } ?: GenLauncherDefaultS3Credentials.ACCESS_KEY
        val secretKey = manifest.s3HostSecretKey?.ifBlank { null } ?: GenLauncherDefaultS3Credentials.SECRET_KEY

        val files: List<ModFileInfo> = minio.listObjects(
            hostAndPort = host,
            bucket = bucket,
            prefix = folder,
            accessKey = accessKey,
            secretKey = secretKey,
        )
        if (files.isEmpty()) throw IOException("S3 listing returned no files for $bucket/$folder")

        val totalSize = files.sumOf { it.size }
        var totalWritten = 0L
        var filesDone = 0

        // S3Updater.cs builds the per-file GET host from S3HostLink.Split(':')[0] -- i.e. it
        // always drops the port and always uses https, even though the *listing* call uses the
        // full host:port endpoint. This is a quirk of the original client, reproduced here.
        val downloadHost = host.substringBefore(':')

        for (fileInfo in files) {
            var attemptsLeft = 3
            var verified = false
            while (!verified && attemptsLeft > 0) {
                attemptsLeft--
                try {
                    val target = getOrCreateNestedFile(destDir, fileInfo.fileName)
                    val alreadyWritten = target.length()

                    if (alreadyWritten >= fileInfo.size && fileInfo.size > 0) {
                        // Already fully present on disk -- the shared post-loop bookkeeping below
                        // (totalWritten += fileInfo.size, filesDone++) runs exactly once per file,
                        // whether it was just downloaded or already complete, so nothing to do here.
                        verified = true
                        continue
                    }

                    val requestedRange = alreadyWritten > 0
                    val url = "https://$downloadHost/$bucket/$folder/${fileInfo.fileName}"
                    val request = Request.Builder().url(url)
                        // Open-ended range: HTTP byte ranges are inclusive, so an explicit end of
                        // `fileInfo.size` (as opposed to `fileInfo.size - 1`) would ask for one
                        // byte past the object's last valid offset. Leaving it open avoids the
                        // off-by-one entirely and still resumes from the right place.
                        .apply { if (requestedRange) header("Range", "bytes=$alreadyWritten-") }
                        .build()

                    client.newCall(request).execute().use { resp ->
                        if (resp.code != 200 && resp.code != 206) {
                            throw IOException("HTTP ${resp.code} downloading ${fileInfo.fileName}")
                        }

                        val (effectiveStart, overwrite) =
                            resolveResumeStart(requestedRange, alreadyWritten, resp)

                        val appendMode = if (effectiveStart > 0 && !overwrite) "wa" else "w"
                        val out = context.contentResolver.openOutputStream(target.uri, appendMode)
                            ?: throw IOException("Could not open ${fileInfo.fileName} for writing")

                        var written = effectiveStart
                        out.use { sink ->
                            resp.body?.byteStream()?.use { source ->
                                val buffer = ByteArray(8 * 1024)
                                var sinceLastEmit = 0
                                while (true) {
                                    val read = source.read(buffer)
                                    if (read <= 0) break
                                    sink.write(buffer, 0, read)
                                    written += read
                                    sinceLastEmit++
                                    if (sinceLastEmit >= 10) {
                                        sinceLastEmit = 0
                                        emit(
                                            DownloadEvent.Progress(
                                                fileInfo.fileName,
                                                totalWritten + written,
                                                totalSize,
                                                filesDone,
                                                files.size,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Mirrors S3Updater.CheckFileSuccessDownload(): only a fixed extension set is
                    // checksummed, and only against a *plain* (non-multipart) ETag -- see
                    // Md5.isComparableToMd5 for why a multipart ETag can't be compared this way.
                    if (Md5.shouldChecksum(fileInfo.fileName) && Md5.isComparableToMd5(fileInfo.eTag)) {
                        val actual = Md5.hex(context.contentResolver, target.uri)
                        if (actual.equals(fileInfo.eTag.trim('"'), ignoreCase = true)) {
                            verified = true
                        } else {
                            emit(DownloadEvent.ChecksumRetry(fileInfo.fileName))
                            target.delete() // corrupt -- don't let the next attempt "resume" onto bad bytes
                        }
                    } else {
                        verified = true
                    }
                } catch (e: IOException) {
                    // A transient network failure mid-stream: whatever was flushed to `target`
                    // before the exception stays on disk, so the next attempt resumes from there
                    // instead of restarting the whole file. Only give up once attempts run out.
                    if (attemptsLeft <= 0) throw e
                }
            }

            if (!verified) throw IOException("Download kept failing for ${fileInfo.fileName}")

            totalWritten += fileInfo.size
            filesDone++
            emit(DownloadEvent.Progress(fileInfo.fileName, totalWritten, totalSize, filesDone, files.size))
        }
    }

    /**
     * Shared HTTP resume validation for both paths. Given that we *asked* for a Range starting at
     * [alreadyWritten] (or didn't, for a fresh download), decides where the incoming body actually
     * starts and whether the local file must be overwritten from scratch instead of appended to:
     *
     * - No range was requested (fresh file) -> start at 0, no overwrite (nothing to overwrite).
     * - 206 Partial Content with a `Content-Range: bytes X-Y/Z` whose `X` matches what we asked
     *   for -> trust it, append from [alreadyWritten].
     * - 206 with a `Content-Range` that does **not** match (server resumed from a different offset
     *   than we asked, or omitted the header entirely) -> can't trust local bytes line up with the
     *   incoming stream; restart from 0.
     * - 200 OK to a ranged request -> the server ignored `Range` entirely and is sending the whole
     *   file from byte 0; restart from 0 rather than appending the full body onto existing bytes.
     */
    private fun resolveResumeStart(
        requestedRange: Boolean,
        alreadyWritten: Long,
        response: okhttp3.Response,
    ): Pair<Long, Boolean> {
        if (!requestedRange) return 0L to false

        if (response.code == 206) {
            val contentRangeStart = parseContentRangeStart(response.header("Content-Range"))
            return if (contentRangeStart == alreadyWritten) {
                alreadyWritten to false
            } else {
                0L to true
            }
        }

        // code == 200: server does not support (or ignored) Range -- it's sending the full body.
        return 0L to true
    }

    /** Parses the start offset out of a `Content-Range: bytes <start>-<end>/<total>` header. */
    private fun parseContentRangeStart(header: String?): Long? =
        header?.let { Regex("""bytes (\d+)-\d+/\d+""").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    // ------------------------------------------------------------------------------- helpers ---

    private fun getOrCreateDir(parent: DocumentFile, path: String): DocumentFile {
        var dir = parent
        for (segment in path.split('/').filter { it.isNotBlank() }) {
            dir = dir.findFile(segment)?.takeIf { it.isDirectory }
                ?: dir.createDirectory(segment)
                ?: throw IOException("Could not create folder '$segment'")
        }
        return dir
    }

    /** `fileInfo.fileName` from S3 listing may itself contain '/' (nested folders in the bucket). */
    private fun getOrCreateNestedFile(destDir: DocumentFile, relativePath: String): DocumentFile {
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        val dir = if (segments.size > 1) getOrCreateDir(destDir, segments.dropLast(1).joinToString("/")) else destDir
        val name = segments.last()
        return dir.findFile(name) ?: dir.createFile("application/octet-stream", name)
            ?: throw IOException("Could not create file '$name'")
    }
}

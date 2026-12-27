package sh.portus.adapter.local.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.localSaveReason
import sh.portus.domain.port.outbound.LocalFileGateway
import sh.portus.domain.port.outbound.RandomAccessSink
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files

class AndroidLocalFileGateway(
    private val context: Context,
) : LocalFileGateway {

    override val downloadsDisplayLabel: String = "Descargas/Portus"
    override val supportsRandomAccessWrite: Boolean = true

    override suspend fun writeToCache(
        fileName: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
    ): DomainResult<LocalFileRef, SftpError> = writeStreamToCache(fileName, mimeType) { output ->
        var totalBytes = 0L
        chunks.collect { bytes ->
            output.write(bytes)
            totalBytes += bytes.size
        }
        DomainResult.ok(totalBytes)
    }

    override suspend fun writeToDownloads(
        fileName: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
    ): DomainResult<LocalFileRef, SftpError> = writeStreamToDownloads(fileName, mimeType) { output ->
        var totalBytes = 0L
        chunks.collect { bytes ->
            output.write(bytes)
            totalBytes += bytes.size
        }
        DomainResult.ok(totalBytes)
    }

    override suspend fun writeStreamToCache(
        fileName: String,
        mimeType: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(fileName)
        val cacheDir = File(context.cacheDir, PREVIEW_CACHE_DIR).apply { mkdirs() }
        val tempFile = File(cacheDir, ".part-${System.nanoTime()}-$safeName")
        try {
            val result = BufferedOutputStream(tempFile.outputStream(), STREAM_BUFFER_BYTES).use { out ->
                writer(out).also { if (it.isSuccess) out.flush() }
            }
            when (result) {
                is DomainResult.Failure -> {
                    runCatching { tempFile.delete() }
                    result
                }
                is DomainResult.Success -> {
                    // Its own folder: the same name from another server must not replace a file that an
                    // external app may still be reading.
                    val outFile = File(Files.createTempDirectory(cacheDir.toPath(), "open-").toFile(), safeName)
                    if (!tempFile.renameTo(outFile)) {
                        tempFile.copyTo(outFile, overwrite = true)
                        tempFile.delete()
                    }
                    prunePreviewCache(cacheDir, keepFile = outFile)
                    DomainResult.ok(
                        LocalFileRef(
                            absolutePath = outFile.absolutePath,
                            fileName = safeName,
                            mimeType = mimeType,
                            sizeBytes = result.value,
                        ),
                    )
                }
            }
        } catch (ce: CancellationException) {
            runCatching { tempFile.delete() }
            throw ce
        } catch (err: Throwable) {
            runCatching { tempFile.delete() }
            DomainResult.err(err.toLocalSaveError(safeName))
        }
    }

    override suspend fun writeStreamToDownloads(
        fileName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(fileName)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeViaMediaStore(safeName, mimeType, modifiedAtEpochMillis, writer)
            } else {
                writeLegacyDownloads(safeName, mimeType, modifiedAtEpochMillis, writer)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            DomainResult.err(err.toLocalSaveError(safeName))
        }
    }

    override suspend fun writeRandomAccessToCache(
        fileName: String,
        mimeType: String,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(fileName)
        val cacheDir = File(context.cacheDir, PREVIEW_CACHE_DIR).apply { mkdirs() }
        val tempFile = File(cacheDir, ".part-${System.nanoTime()}-$safeName")
        try {
            val result = RandomAccessFile(tempFile, "rw").use { raf ->
                writer(FileChannelRandomAccessSink(raf.channel))
            }
            when (result) {
                is DomainResult.Failure -> {
                    runCatching { tempFile.delete() }
                    result
                }
                is DomainResult.Success -> {
                    // Its own folder: the same name from another server must not replace a file that an
                    // external app may still be reading.
                    val outFile = File(Files.createTempDirectory(cacheDir.toPath(), "open-").toFile(), safeName)
                    if (!tempFile.renameTo(outFile)) {
                        tempFile.copyTo(outFile, overwrite = true)
                        tempFile.delete()
                    }
                    prunePreviewCache(cacheDir, keepFile = outFile)
                    DomainResult.ok(
                        LocalFileRef(
                            absolutePath = outFile.absolutePath,
                            fileName = safeName,
                            mimeType = mimeType,
                            sizeBytes = result.value,
                        ),
                    )
                }
            }
        } catch (ce: CancellationException) {
            runCatching { tempFile.delete() }
            throw ce
        } catch (err: Throwable) {
            runCatching { tempFile.delete() }
            DomainResult.err(err.toLocalSaveError(safeName))
        }
    }

    override suspend fun writeRandomAccessToDownloads(
        fileName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(fileName)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeRandomAccessViaMediaStore(safeName, mimeType, modifiedAtEpochMillis, writer)
            } else {
                writeLegacyRandomAccessDownloads(safeName, mimeType, modifiedAtEpochMillis, writer)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            DomainResult.err(err.toLocalSaveError(safeName))
        }
    }

    /**
     * MediaStore appends the extension of the declared type when the one in the name does not belong to
     * it: "compose.yml" declared as text/plain is saved as "compose.yml.txt". Declaring the type Android
     * itself gives that extension keeps the name.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun pendingDownload(safeName: String) = ContentValues().apply {
        val extension = safeName.drop(1).substringAfterLast('.', "").lowercase()
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
        put(MediaStore.Downloads.MIME_TYPE, mimeType)
        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Portus")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }

    /** The name MediaStore settled on: "foto (1).jpg" when "foto.jpg" was taken. */
    private fun savedName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun writeRandomAccessViaMediaStore(
        safeName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pendingDownload(safeName))
            ?: return writeLegacyRandomAccessDownloads(safeName, mimeType, modifiedAtEpochMillis, writer)

        try {
            val pfd = runCatching { resolver.openFileDescriptor(uri, "rw") }.getOrNull()
                ?: runCatching { resolver.openFileDescriptor(uri, "w") }.getOrNull()

            val result: DomainResult<Long, SftpError> = if (pfd != null) {
                pfd.use { fd ->
                    FileOutputStream(fd.fileDescriptor).use { fos ->
                        writer(FileChannelRandomAccessSink(fos.channel))
                    }
                }
            } else {
                // Fallback if provider does not expose a seekable ParcelFileDescriptor:
                // stage positional writes in app cache then stream-copy into MediaStore.
                val stagingDir = File(context.cacheDir, PREVIEW_CACHE_DIR).apply { mkdirs() }
                val stagingFile = File(stagingDir, ".stage-${System.nanoTime()}-$safeName")
                try {
                    val staged = RandomAccessFile(stagingFile, "rw").use { raf ->
                        writer(FileChannelRandomAccessSink(raf.channel))
                    }
                    if (staged is DomainResult.Success) {
                        val rawOut = resolver.openOutputStream(uri)
                            ?: error("No se pudo abrir stream de MediaStore")
                        BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES).use { out ->
                            stagingFile.inputStream().use { input ->
                                input.copyTo(out, STREAM_BUFFER_BYTES)
                            }
                            out.flush()
                        }
                    }
                    staged
                } finally {
                    runCatching { stagingFile.delete() }
                }
            }

            return when (result) {
                is DomainResult.Failure -> {
                    runCatching { resolver.delete(uri, null, null) }
                    result
                }
                is DomainResult.Success -> {
                    keepDate(uri, modifiedAtEpochMillis)
                    val done = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, done, null, null)
                    DomainResult.ok(
                        LocalFileRef(
                            absolutePath = uri.toString(),
                            fileName = savedName(uri) ?: safeName,
                            mimeType = mimeType,
                            sizeBytes = result.value,
                        ),
                    )
                }
            }
        } catch (ce: CancellationException) {
            runCatching { resolver.delete(uri, null, null) }
            throw ce
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun writeLegacyRandomAccessDownloads(
        safeName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Portus",
        )
        val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
            publicDir
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Portus")
                .apply { mkdirs() }
        }
        val outFile = resolveUniqueFile(targetDir, safeName)
        try {
            val result = RandomAccessFile(outFile, "rw").use { raf ->
                writer(FileChannelRandomAccessSink(raf.channel))
            }
            if (result is DomainResult.Success) keepDate(outFile, modifiedAtEpochMillis)
            return when (result) {
                is DomainResult.Failure -> {
                    runCatching { outFile.delete() }
                    result
                }
                is DomainResult.Success -> DomainResult.ok(
                    LocalFileRef(
                        absolutePath = outFile.absolutePath,
                        fileName = outFile.name,
                        mimeType = mimeType,
                        sizeBytes = result.value,
                    ),
                )
            }
        } catch (ce: CancellationException) {
            runCatching { outFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun writeViaMediaStore(
        safeName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pendingDownload(safeName))
            ?: return writeLegacyDownloads(safeName, mimeType, modifiedAtEpochMillis, writer)

        try {
            val rawOut = resolver.openOutputStream(uri)
                ?: error("No se pudo abrir stream de MediaStore")
            val result = BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES).use { out ->
                writer(out).also { if (it.isSuccess) out.flush() }
            }
            return when (result) {
                is DomainResult.Failure -> {
                    runCatching { resolver.delete(uri, null, null) }
                    result
                }
                is DomainResult.Success -> {
                    keepDate(uri, modifiedAtEpochMillis)
                    val done = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, done, null, null)
                    DomainResult.ok(
                        LocalFileRef(
                            absolutePath = uri.toString(),
                            fileName = savedName(uri) ?: safeName,
                            mimeType = mimeType,
                            sizeBytes = result.value,
                        ),
                    )
                }
            }
        } catch (ce: CancellationException) {
            runCatching { resolver.delete(uri, null, null) }
            throw ce
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun writeLegacyDownloads(
        safeName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Portus",
        )
        val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
            publicDir
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Portus")
                .apply { mkdirs() }
        }
        val outFile = resolveUniqueFile(targetDir, safeName)
        try {
            val result = BufferedOutputStream(outFile.outputStream(), STREAM_BUFFER_BYTES).use { out ->
                writer(out).also { if (it.isSuccess) out.flush() }
            }
            if (result is DomainResult.Success) keepDate(outFile, modifiedAtEpochMillis)
            return when (result) {
                is DomainResult.Failure -> {
                    runCatching { outFile.delete() }
                    result
                }
                is DomainResult.Success -> DomainResult.ok(
                    LocalFileRef(
                        absolutePath = outFile.absolutePath,
                        fileName = outFile.name,
                        mimeType = mimeType,
                        sizeBytes = result.value,
                    ),
                )
            }
        } catch (ce: CancellationException) {
            runCatching { outFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        }
    }

    /**
     * Dates a finished download while it is still pending: publishing it makes MediaStore read the date from
     * the file, and that is the only way in, since apps can not write that column. An app may date its own
     * files by path from Android 11 on; Android 10 refuses, and the file keeps the date of the download.
     */
    private fun keepDate(pending: Uri, modifiedAtEpochMillis: Long) {
        runCatching {
            context.contentResolver.query(pending, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) keepDate(File(cursor.getString(0)), modifiedAtEpochMillis)
            }
        }
    }

    private fun keepDate(file: File, modifiedAtEpochMillis: Long) {
        if (modifiedAtEpochMillis > 0L) file.setLastModified(modifiedAtEpochMillis)
    }

    private fun resolveUniqueFile(dir: File, safeName: String): File {
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate
        val dot = safeName.lastIndexOf('.')
        val base = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    internal fun prunePreviewCache(
        cacheDir: File,
        keepFile: File? = null,
        maxTotalBytes: Long = MAX_PREVIEW_CACHE_BYTES,
        recentGraceMillis: Long = PREVIEW_RECENT_GRACE_MS,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val entries = cacheDir.walk().filter { it.isFile }.toList()
        val keepPath = keepFile?.absolutePath

        // 1. Delete orphaned .part-/.stage- temp files older than 30 min
        val stalePartCutoff = nowMillis - STALE_PART_MAX_AGE_MS
        for (file in entries) {
            if ((file.name.startsWith(".part-") || file.name.startsWith(".stage-")) &&
                file.lastModified() < stalePartCutoff
            ) {
                runCatching { file.delete() }
            }
        }

        // 2. Evict oldest cached previews beyond maxTotalBytes, never touching keepFile or files
        //    opened within recentGraceMillis (an external viewer may still hold the FileProvider FD).
        val completed = entries
            .filter { it.exists() && !it.name.startsWith(".part-") && !it.name.startsWith(".stage-") }
            .sortedBy { it.lastModified() }
        var totalSize = completed.sumOf { it.length() }
        if (totalSize <= maxTotalBytes) return

        val recentCutoff = nowMillis - recentGraceMillis
        for (candidate in completed) {
            if (totalSize <= maxTotalBytes) break
            if (candidate.absolutePath == keepPath) continue
            if (candidate.lastModified() >= recentCutoff) continue
            val len = candidate.length()
            if (runCatching { candidate.delete() }.getOrDefault(false)) {
                totalSize -= len
                if (candidate.parentFile != cacheDir) candidate.parentFile?.delete()
            }
        }
    }

    companion object {
        const val PREVIEW_CACHE_DIR = "sftp_preview"
        private const val STREAM_BUFFER_BYTES = 256 * 1024
        private const val MAX_PREVIEW_CACHE_BYTES = 512L * 1024 * 1024
        private const val PREVIEW_RECENT_GRACE_MS = 10L * 60 * 1000
        private const val STALE_PART_MAX_AGE_MS = 30L * 60 * 1000

        fun sanitizeFileName(raw: String): String {
            val leaf = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = leaf.replace(Regex("[\\u0000-\\u001F]"), "_")
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "archivo" else cleaned
        }
    }
}

/**
 * Lock-free POSIX pwrite-backed [RandomAccessSink] over NIO [FileChannel].
 * Safe for concurrent non-overlapping writes from parallel SFTP transfer workers.
 */
private class FileChannelRandomAccessSink(
    private val channel: FileChannel,
) : RandomAccessSink {
    override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
        if (length <= 0) return
        var pos = fileOffset
        val buffer = ByteBuffer.wrap(data, dataOffset, length)
        while (buffer.hasRemaining()) {
            val written = channel.write(buffer, pos)
            if (written <= 0) {
                throw IOException("Escritura posicional incompleta en offset $pos")
            }
            pos += written
        }
    }
}

/** A failed local write, worded by its cause: a full phone or any other write problem. */
internal fun Throwable.toLocalSaveError(fileName: String): SftpError = SftpError.Failed(localSaveReason(), fileName)

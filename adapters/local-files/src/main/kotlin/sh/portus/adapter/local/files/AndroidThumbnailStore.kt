@file:Suppress("ExifInterface")

package sh.portus.adapter.local.files

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.port.outbound.ThumbnailStore
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Disk cache of downscaled WebP thumbnails (`cacheDir/thumbnails`), bounded by an LRU budget.
 * Cells crop a thumbnail to fill themselves, so it is sized by its short side ([shortSidePx]),
 * with the long side capped ([maxLongSidePx]) and never enlarged (see [thumbnailSizeFor]).
 * Images are decoded with subsampling (never at full resolution) and PDFs render page 1 via
 * the platform [PdfRenderer] onto a white canvas; temporary source files are deleted right after.
 */
class AndroidThumbnailStore internal constructor(
    context: Context,
    private val shortSidePx: Int = SHORT_SIDE_PX,
    private val maxLongSidePx: Int = MAX_LONG_SIDE_PX,
    private val maxCacheBytes: Long = 64L * 1024 * 1024,
    private val pdfPageRenderer: (File, sizeFor: (Int, Int) -> Pair<Int, Int>) -> Bitmap?,
) : ThumbnailStore {

    constructor(
        context: Context,
        shortSidePx: Int = SHORT_SIDE_PX,
        maxLongSidePx: Int = MAX_LONG_SIDE_PX,
        maxCacheBytes: Long = 64L * 1024 * 1024,
    ) : this(context, shortSidePx, maxLongSidePx, maxCacheBytes, ::renderPlatformPdfFirstPage)

    private val cacheRoot = context.applicationContext.cacheDir
    private val dir = File(cacheRoot, THUMBS_DIR)
    private val pdfRenderMutex = Mutex()
    private val legacyDropped = AtomicBoolean(false)

    private fun sizeFor(width: Int, height: Int) = thumbnailSizeFor(width, height, shortSidePx, maxLongSidePx)

    override fun lookup(key: String): String? {
        val file = File(dir, "$key.webp")
        if (!file.isFile || file.length() <= 0L) return null
        file.setLastModified(System.currentTimeMillis()) // LRU touch
        return file.absolutePath
    }

    override suspend fun store(
        key: String,
        kind: ThumbnailKind,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<String, SftpError> = withContext(Dispatchers.IO) {
        // Older versions cached 320 px thumbnails elsewhere: too small to fill a cell, so drop them.
        if (legacyDropped.compareAndSet(false, true)) File(cacheRoot, LEGACY_THUMBS_DIR).deleteRecursively()
        dir.mkdirs()
        val source = File(dir, ".src-${System.nanoTime()}")
        try {
            val written = BufferedOutputStream(FileOutputStream(source), 64 * 1024).use { out ->
                writer(out).also { if (it.isSuccess) out.flush() }
            }
            if (written is DomainResult.Failure) return@withContext written

            val bitmap = when (kind) {
                ThumbnailKind.IMAGE -> decodeDownsampled(source)
                    ?: return@withContext DomainResult.err(SftpError.Unknown("Formato de imagen no compatible"))
                ThumbnailKind.PDF -> renderPdfFirstPage(source)
                    ?: return@withContext DomainResult.err(SftpError.Unknown("PDF no compatible para miniatura"))
            }
            val target = File(dir, "$key.webp")
            val temp = File(dir, ".tmp-$key-${System.nanoTime()}")
            val compressed = try {
                FileOutputStream(temp).use { out -> bitmap.compress(webpFormat(), WEBP_QUALITY, out) }
            } catch (t: Throwable) {
                temp.delete()
                throw t
            } finally {
                bitmap.recycle()
            }
            if (!compressed) {
                temp.delete()
                return@withContext DomainResult.err(SftpError.Unknown("No se pudo codificar la miniatura"))
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            prune(keep = target)
            DomainResult.ok(target.absolutePath)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            DomainResult.err(SftpError.Unknown("PDF protegido con contraseña"))
        } catch (_: OutOfMemoryError) {
            DomainResult.err(SftpError.Unknown("Archivo demasiado grande para la miniatura"))
        } catch (t: Throwable) {
            DomainResult.err(SftpError.Unknown(t.message ?: "No se pudo generar la miniatura"))
        } finally {
            source.delete()
        }
    }

    internal suspend fun renderPdfFirstPage(file: File): Bitmap? {
        if (!hasPdfHeader(file)) return null
        // Native PDFium backing PdfRenderer is not guaranteed thread-safe across concurrent instances.
        return pdfRenderMutex.withLock { pdfPageRenderer(file, ::sizeFor) }
    }

    /** PDF spec (ISO 32000-1) allows `%PDF-` anywhere within the first 1024 bytes. */
    internal fun hasPdfHeader(file: File): Boolean {
        if (!file.isFile || file.length() < PDF_MAGIC.size) return false
        val probe = ByteArray(minOf(file.length(), 1024L).toInt())
        val read = runCatching {
            FileInputStream(file).use { it.read(probe) }
        }.getOrDefault(0)
        if (read < PDF_MAGIC.size) return false
        outer@ for (i in 0..(read - PDF_MAGIC.size)) {
            for (j in PDF_MAGIC.indices) {
                if (probe[i + j] != PDF_MAGIC[j]) continue@outer
            }
            return true
        }
        return false
    }

    internal fun decodeDownsampled(file: File): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                // ImageDecoder applies EXIF orientation and handles HEIF/AVIF/animated WebP (first frame).
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val (targetW, targetH) = sizeFor(info.size.width, info.size.height)
                    if (targetW < info.size.width) decoder.setTargetSize(targetW, targetH)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }
        return decodeWithBitmapFactory(file)
    }

    private fun decodeWithBitmapFactory(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val (targetW, targetH) = sizeFor(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null

        val scaled = if (decoded.width > targetW) {
            decoded.scale(targetW, targetH).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        return applyExifOrientation(file, scaled)
    }

    // Platform ExifInterface is reliable on API 26+ (minSdk); the androidx copy is only needed below N.
    @SuppressLint("ExifInterface")
    private fun applyExifOrientation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    @Suppress("DEPRECATION")
    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    internal fun prune(keep: File? = null) {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".webp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxCacheBytes) return
        val target = (maxCacheBytes * 0.8).toLong()
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= target) break
            if (file == keep) continue
            val len = file.length()
            if (file.delete()) total -= len
        }
    }

    companion object {
        const val THUMBS_DIR = "thumbnails"
        private const val LEGACY_THUMBS_DIR = "thumbs"

        /** Enough for a cell two columns wide on a dense screen once the picture is cropped to fill it. */
        const val SHORT_SIDE_PX = 512
        const val MAX_LONG_SIDE_PX = 1536
        private const val WEBP_QUALITY = 82
        private val PDF_MAGIC = byteArrayOf('%'.code.toByte(), 'P'.code.toByte(), 'D'.code.toByte(), 'F'.code.toByte(), '-'.code.toByte())

        /**
         * The thumbnail size for a [width] x [height] picture: the short side brought down to
         * [shortSide], unless that makes the long side exceed [maxLongSide]; never enlarged.
         */
        internal fun thumbnailSizeFor(
            width: Int,
            height: Int,
            shortSide: Int = SHORT_SIDE_PX,
            maxLongSide: Int = MAX_LONG_SIDE_PX,
        ): Pair<Int, Int> {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val scale = minOf(1f, shortSide.toFloat() / min(w, h), maxLongSide.toFloat() / max(w, h))
            return (w * scale).roundToInt().coerceAtLeast(1) to (h * scale).roundToInt().coerceAtLeast(1)
        }

        private fun renderPlatformPdfFirstPage(file: File, sizeFor: (Int, Int) -> Pair<Int, Int>): Bitmap? =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    renderer.openPage(0).use { page ->
                        val (targetW, targetH) = sizeFor(page.width, page.height)
                        val bitmap = createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE) // PDF pages are transparent by default
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bitmap
                        } catch (t: Throwable) {
                            bitmap.recycle()
                            throw t
                        }
                    }
                }
            }
    }
}

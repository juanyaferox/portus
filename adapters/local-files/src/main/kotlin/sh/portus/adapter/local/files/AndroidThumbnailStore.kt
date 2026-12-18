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
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Disk cache of downscaled WebP thumbnails (`cacheDir/thumbs`), bounded by an LRU budget.
 * Images are decoded with subsampling (never at full resolution) and PDFs render page 1 via
 * the platform [PdfRenderer] onto a white canvas; temporary source files are deleted right after.
 */
class AndroidThumbnailStore internal constructor(
    context: Context,
    private val maxDimensionPx: Int = 320,
    private val maxCacheBytes: Long = 64L * 1024 * 1024,
    private val pdfPageRenderer: (File, Int) -> Bitmap?,
) : ThumbnailStore {

    constructor(
        context: Context,
        maxDimensionPx: Int = 320,
        maxCacheBytes: Long = 64L * 1024 * 1024,
    ) : this(context, maxDimensionPx, maxCacheBytes, ::renderPlatformPdfFirstPage)

    private val dir = File(context.applicationContext.cacheDir, THUMBS_DIR)
    private val pdfRenderMutex = Mutex()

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
        dir.mkdirs()
        val source = File(dir, ".src-${System.nanoTime()}")
        try {
            val written = BufferedOutputStream(FileOutputStream(source), 64 * 1024).use { out ->
                writer(out).also { if (it.isSuccess) out.flush() }
            }
            if (written is DomainResult.Failure) return@withContext written

            val bitmap = when (kind) {
                ThumbnailKind.IMAGE -> decodeDownsampled(source, maxDimensionPx)
                    ?: return@withContext DomainResult.err(SftpError.Unknown("Formato de imagen no compatible"))
                ThumbnailKind.PDF -> renderPdfFirstPage(source, maxDimensionPx)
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

    internal suspend fun renderPdfFirstPage(file: File, maxDim: Int): Bitmap? {
        if (!hasPdfHeader(file)) return null
        // Native PDFium backing PdfRenderer is not guaranteed thread-safe across concurrent instances.
        return pdfRenderMutex.withLock { pdfPageRenderer(file, maxDim) }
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

    internal fun decodeDownsampled(file: File, maxDim: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                // ImageDecoder applies EXIF orientation and handles HEIF/AVIF/animated WebP (first frame).
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    val scale = max(width, height).toFloat() / maxDim
                    if (scale > 1f) {
                        decoder.setTargetSize(
                            (width / scale).roundToInt().coerceAtLeast(1),
                            (height / scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }
        return decodeWithBitmapFactory(file, maxDim)
    }

    private fun decodeWithBitmapFactory(file: File, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null

        val longest = max(decoded.width, decoded.height)
        val scaled = if (longest > maxDim) {
            val ratio = maxDim.toFloat() / longest
            decoded.scale(
                (decoded.width * ratio).roundToInt().coerceAtLeast(1),
                (decoded.height * ratio).roundToInt().coerceAtLeast(1),
            ).also { if (it !== decoded) decoded.recycle() }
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
        const val THUMBS_DIR = "thumbs"
        private const val WEBP_QUALITY = 82
        private val PDF_MAGIC = byteArrayOf('%'.code.toByte(), 'P'.code.toByte(), 'D'.code.toByte(), 'F'.code.toByte(), '-'.code.toByte())

        internal fun computePdfThumbnailSize(pageWidth: Int, pageHeight: Int, maxDim: Int): Pair<Int, Int> {
            val safeMax = maxDim.coerceAtLeast(1)
            val w = pageWidth.coerceAtLeast(1)
            val h = pageHeight.coerceAtLeast(1)
            val scale = safeMax.toFloat() / max(w, h).toFloat()
            return (w * scale).roundToInt().coerceIn(1, safeMax) to
                (h * scale).roundToInt().coerceIn(1, safeMax)
        }

        private fun renderPlatformPdfFirstPage(file: File, maxDim: Int): Bitmap? =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    renderer.openPage(0).use { page ->
                        val (targetW, targetH) = computePdfThumbnailSize(page.width, page.height, maxDim)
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

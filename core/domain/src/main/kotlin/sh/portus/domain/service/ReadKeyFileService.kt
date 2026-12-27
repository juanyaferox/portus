package sh.portus.domain.service

import java.io.IOException
import kotlinx.coroutines.withContext
import sh.portus.domain.model.OfferedKey
import sh.portus.domain.port.inbound.ReadKeyFileUseCase
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.LocalSourceGateway

class ReadKeyFileService(
    private val localSourceGateway: LocalSourceGateway,
    private val dispatchers: DispatcherProvider,
) : ReadKeyFileUseCase {

    override suspend fun readKeyFile(ref: String): OfferedKey = withContext(dispatchers.io) {
        val source = localSourceGateway.open(ref).getOrNull() ?: return@withContext OfferedKey.Unreadable
        try {
            // One byte more than a key may take tells a bigger file without reading it.
            val bytes = ByteArray(MAX_KEY_FILE_BYTES + 1)
            var size = 0
            while (size < bytes.size) {
                val read = source.readAt(size.toLong(), bytes, size, bytes.size - size)
                if (read <= 0) break
                size += read
            }
            if (size > MAX_KEY_FILE_BYTES) OfferedKey.NotAKey else OfferedKey.of(String(bytes, 0, size, Charsets.UTF_8))
        } catch (_: IOException) {
            OfferedKey.Unreadable
        } finally {
            source.close()
        }
    }

    private companion object {
        /** Real keys take a few KB. */
        const val MAX_KEY_FILE_BYTES = 64 * 1024
    }
}

package sh.portus.adapter.documents

import android.os.ProxyFileDescriptorCallback
import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.runBlocking
import sh.portus.domain.model.DomainResult
import sh.portus.domain.port.inbound.DocumentReader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** A file of a server as another app reads it: each read goes to the server, nothing is kept on the phone. */
internal class ReadingDocument(
    private val reader: DocumentReader,
    private val onClosed: () -> Unit,
) : ProxyFileDescriptorCallback() {
    override fun onGetSize(): Long = reader.sizeBytes

    override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
        when (val read = runBlocking { reader.readAt(offset, data, size) }) {
            is DomainResult.Failure -> throw ErrnoException("read", OsConstants.EIO)
            is DomainResult.Success -> read.value
        }

    override fun onRelease() {
        reader.close()
        onClosed()
    }
}

/**
 * The phone copy [file] while another app writes in it. Android says when the last one that had it open
 * lets go, whatever the app did with it, which a plain descriptor of the file does not.
 */
internal class WritingDocument(
    file: File,
    /** Whether it has to be uploaded even if nothing is written in it: it was opened to empty it. */
    private var isChanged: Boolean,
    private val onClosed: (isChanged: Boolean) -> Unit,
) : ProxyFileDescriptorCallback() {
    private val copy = RandomAccessFile(file, "rw")

    override fun onGetSize(): Long = trying("fstat") { copy.length() }

    override fun onRead(offset: Long, size: Int, data: ByteArray): Int = trying("read") {
        copy.seek(offset)
        var done = 0
        while (done < size) {
            val read = copy.read(data, done, size - done)
            if (read < 0) break
            done += read
        }
        done
    }

    override fun onWrite(offset: Long, size: Int, data: ByteArray): Int = trying("write") {
        isChanged = true
        copy.seek(offset)
        copy.write(data, 0, size)
        size
    }

    override fun onFsync() = trying("fsync") { copy.fd.sync() }

    override fun onRelease() {
        runCatching { copy.close() }
        onClosed(isChanged)
    }

    /** The app that writes must learn that the phone is full, and not find a file cut short later. */
    private fun <T> trying(what: String, action: () -> T): T = try {
        action()
    } catch (io: IOException) {
        throw io.cause as? ErrnoException ?: ErrnoException(what, OsConstants.EIO, io)
    }
}

package sh.portus.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.service.RemoteFileReader
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteFileReaderTest {

    private val file = Random(7).nextBytes(3_000_000)
    private val asked = ArrayList<Pair<Long, Int>>()

    private fun TestScope.reader(
        size: Long = file.size.toLong(),
        scope: CoroutineScope = backgroundScope,
        fetch: suspend (Long, Int) -> DomainResult<ByteArray, SftpError> = { offset, length -> DomainResult.ok(fromFile(offset, length)) },
    ) = RemoteFileReader(size, scope) { offset, length ->
        asked += offset to length
        fetch(offset, length)
    }

    private fun fromFile(offset: Long, length: Int): ByteArray =
        file.copyOfRange(offset.toInt().coerceAtMost(file.size), (offset + length).toInt().coerceAtMost(file.size))

    private suspend fun RemoteFileReader.read(position: Long, length: Int): ByteArray {
        val buffer = ByteArray(length)
        val count = (readAt(position, buffer, length) as DomainResult.Success).value
        return buffer.copyOf(count)
    }

    @Test
    fun `a file read from start to end arrives whole in a few big requests`() = runTest {
        val reader = reader()
        val step = 128 * 1024

        var read = ByteArray(0)
        while (read.size < file.size) read += reader.read(read.size.toLong(), step)

        assertArrayEquals(file, read)
        assertEquals(0, reader.read(file.size.toLong(), step).size, "past the end there is nothing")
        assertTrue(asked.size < 8, "it asked the server ${asked.size} times")
        assertEquals(asked.size, asked.distinct().size, "nothing is asked for twice")
    }

    @Test
    fun `the next part is on its way before it is needed`() = runTest {
        val reader = reader()

        reader.read(0L, 1_000)
        runCurrent()
        assertEquals(1, asked.size, "a look at the beginning asks for no more")

        val first = asked.single().second
        reader.read(first - 1_000L, 1_000)
        runCurrent()
        assertEquals(first.toLong(), asked.last().first)
    }

    @Test
    fun `reads all over the file get the right bytes`() = runTest {
        val reader = reader()
        val random = Random(3)

        repeat(200) {
            val position = random.nextLong(file.size.toLong())
            val length = random.nextInt(1, 200_000)
            assertArrayEquals(fromFile(position, length), reader.read(position, length), "at $position, $length bytes")
        }
    }

    @Test
    fun `a failed read says why and the next one asks again`() = runTest {
        var down = true
        val reader = reader { offset, length ->
            if (down) DomainResult.err(SftpError.Disconnected()) else DomainResult.ok(fromFile(offset, length))
        }

        assertEquals(DomainResult.err(SftpError.Disconnected()), reader.readAt(0L, ByteArray(10), 10))

        down = false
        assertArrayEquals(fromFile(0L, 10), reader.read(0L, 10))
    }

    @Test
    fun `a file that got shorter fails instead of passing for a whole one`() = runTest {
        val reader = reader(size = file.size + 500L)

        assertEquals(
            DomainResult.err(SftpError.Failed(FailureReason.REMOTE_FILE_CHANGED)),
            reader.readAt(file.size.toLong(), ByteArray(100), 100),
        )
    }

    @Test
    fun `going back to a part still on its way waits for it`() = runTest {
        val answer = CompletableDeferred<Unit>()
        val slow = 256 * 1024L
        val reader = reader { offset, length ->
            if (offset == slow) answer.await()
            DomainResult.ok(fromFile(offset, length))
        }
        reader.read(0L, 10)
        reader.read(slow - 10, 10)
        reader.read(1_500_000L, 10)
        reader.read(2_500_000L, 10)

        val position = slow + 400_000L
        val back = async { reader.read(position, 10) }
        runCurrent()
        answer.complete(Unit)

        assertArrayEquals(fromFile(position, 10), back.await())
    }

    @Test
    fun `closing it stops what it was fetching`() = runTest {
        var stopped = false
        val reader = reader { _, _ ->
            try {
                awaitCancellation()
            } finally {
                stopped = true
            }
        }
        backgroundScope.launch { reader.readAt(0L, ByteArray(10), 10) }
        runCurrent()

        reader.close()
        runCurrent()

        assertTrue(stopped)
    }
}

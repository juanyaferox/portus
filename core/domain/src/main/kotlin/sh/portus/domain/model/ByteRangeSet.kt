package sh.portus.domain.model

import java.util.TreeMap

/**
 * Half-open byte span `[start, endExclusive)`.
 */
data class ByteSpan(
    val start: Long,
    val endExclusive: Long,
) {
    init {
        require(start >= 0L) { "ByteSpan start must be >= 0, was $start" }
        require(endExclusive >= start) { "ByteSpan end ($endExclusive) must be >= start ($start)" }
    }

    val length: Long get() = endExclusive - start
    val isEmpty: Boolean get() = length == 0L

    companion object {
        fun ofLength(start: Long, length: Long): ByteSpan = ByteSpan(start, start + length)
    }
}

/**
 * Thread-safe set of disjoint, merged byte spans.
 *
 * Tracks exactly which bytes of a file are already persisted so an interrupted multi-connection
 * transfer can resume by fetching only the gaps instead of starting over.
 */
class ByteRangeSet {
    private val spans = TreeMap<Long, Long>() // start -> endExclusive, always disjoint & merged

    @Synchronized
    fun add(start: Long, length: Long) {
        if (length <= 0L) return
        require(start >= 0L) { "start must be >= 0, was $start" }
        var newStart = start
        var newEnd = start + length

        // Merge with a span that starts before (or at) newStart and touches/overlaps it.
        spans.floorEntry(newStart)?.let { (s, e) ->
            if (e >= newStart) {
                newStart = minOf(newStart, s)
                newEnd = maxOf(newEnd, e)
                spans.remove(s)
            }
        }
        // Absorb every following span that starts inside (or touches) the new one.
        while (true) {
            val next = spans.ceilingEntry(newStart) ?: break
            if (next.key > newEnd) break
            newEnd = maxOf(newEnd, next.value)
            spans.remove(next.key)
        }
        spans[newStart] = newEnd
    }

    @Synchronized
    fun coveredBytes(): Long = spans.entries.sumOf { it.value - it.key }

    /** Bytes covered inside `[0, limit)`. */
    @Synchronized
    fun coveredBytesWithin(limit: Long): Long = spans.entries.sumOf { (s, e) ->
        (minOf(e, limit) - s).coerceAtLeast(0L)
    }

    /** Length of the contiguous prefix starting at offset 0. */
    @Synchronized
    fun contiguousPrefix(): Long {
        val first = spans.firstEntry() ?: return 0L
        return if (first.key == 0L) first.value else 0L
    }

    @Synchronized
    fun isComplete(totalBytes: Long): Boolean =
        totalBytes <= 0L || (spans.size == 1 && spans.firstKey() == 0L && spans.firstEntry().value >= totalBytes)

    /** Gaps inside `[0, totalBytes)` that still need to be fetched, in ascending order. */
    @Synchronized
    fun missingWithin(totalBytes: Long): List<ByteSpan> {
        if (totalBytes <= 0L) return emptyList()
        val missing = ArrayList<ByteSpan>()
        var cursor = 0L
        for ((s, e) in spans) {
            if (s >= totalBytes) break
            if (s > cursor) missing += ByteSpan(cursor, s)
            cursor = maxOf(cursor, e)
            if (cursor >= totalBytes) break
        }
        if (cursor < totalBytes) missing += ByteSpan(cursor, totalBytes)
        return missing
    }

    @Synchronized
    fun snapshot(): List<ByteSpan> = spans.map { (s, e) -> ByteSpan(s, e) }

    @Synchronized
    fun clear() = spans.clear()

    @Synchronized
    override fun toString(): String = spans.entries.joinToString(prefix = "[", postfix = "]") { "${it.key}..${it.value}" }
}

package sh.portus.domain.service

import sh.portus.domain.model.FileKindClassifier
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import java.text.Normalizer

/** Names as a person reads them: without case or accents, and with their numbers counted. */
internal object ReadableName {
    private val accents = Regex("\\p{Mn}+")

    fun fold(name: String): String {
        val plain = if (name.all { it.code < 128 }) name else accents.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "")
        return plain.lowercase()
    }

    /** Compares folded names: "foto2" goes before "foto10". */
    fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i] in '0'..'9' && b[j] in '0'..'9') {
                val endA = a.endOfNumber(i)
                val endB = b.endOfNumber(j)
                // By digits instead of by value: a name can hold a number longer than any integer.
                val numberA = a.substring(i, endA).trimStart('0')
                val numberB = b.substring(j, endB).trimStart('0')
                val byNumber = compareValuesBy(numberA, numberB, { it.length }, { it })
                if (byNumber != 0) return byNumber
                i = endA
                j = endB
            } else {
                if (a[i] != b[j]) return a[i].compareTo(b[j])
                i++
                j++
            }
        }
        val byLength = (a.length - i).compareTo(b.length - j)
        return if (byLength != 0) byLength else a.length.compareTo(b.length)
    }

    private fun String.endOfNumber(from: Int): Int {
        var end = from
        while (end < length && this[end] in '0'..'9') end++
        return end
    }
}

object NodeSorter {
    /** What a node is compared by, worked out once: sorting compares each of them many times. */
    private class Row(val node: RemoteNode) {
        val isFolder = node.isNavigableDirectory
        val name = ReadableName.fold(node.name)

        // The size of a folder is that of its table, and a dot in its name is not an extension.
        val size = if (isFolder) 0L else node.sizeBytes
        val extension = if (isFolder) "" else FileKindClassifier.extensionOf(node.name)
    }

    fun filterAndSort(
        nodes: List<RemoteNode>,
        preferences: UserPreferences,
        query: String = "",
    ): List<RemoteNode> {
        val wanted = ReadableName.fold(query.trim())
        val rows = nodes.asSequence()
            .filter { preferences.showDotfiles || !it.isHidden }
            .map(::Row)
            .filter { wanted.isEmpty() || wanted in it.name }

        val byName = Comparator<Row> { a, b -> ReadableName.compare(a.name, b.name) }.thenBy { it.node.name }
        val byField = when (preferences.sortField) {
            SortField.NAME -> byName
            SortField.SIZE -> compareBy { it.size }
            SortField.MODIFIED -> compareBy { it.node.modifiedAtEpochMillis }
            SortField.TYPE -> compareBy { it.extension }
        }
        val directed = if (preferences.sortDirection == SortDirection.ASCENDING) byField else byField.reversed()
        val sorted = directed.then(byName)
        val order = if (preferences.foldersFirst) compareByDescending<Row> { it.isFolder }.then(sorted) else sorted
        return rows.sortedWith(order).map { it.node }.toList()
    }
}

object NameTruncator {
    /**
     * Smart middle-truncation preserving the file extension so filenames like
     * `docker-compose.override.yml` remain recognizable at 4-6 column density.
     */
    fun truncate(name: String, columns: GridColumns): String {
        if (columns.value <= 1) return name
        val maxLen = when (columns.value) {
            2 -> 32
            3 -> 22
            4 -> 16
            5 -> 11
            else -> 9
        }
        if (name.length <= maxLen) return name

        val lower = name.lowercase()
        val ext = when {
            lower.endsWith(".tar.gz") -> name.takeLast(7)
            lower.endsWith(".tar.xz") -> name.takeLast(7)
            lower.endsWith(".tar.zst") -> name.takeLast(8)
            else -> {
                val dot = name.lastIndexOf('.')
                if (dot > 0 && dot > name.length - 7) name.substring(dot) else ""
            }
        }

        if (ext.isNotEmpty() && ext.length + 3 < maxLen) {
            val prefixBudget = maxOf(3, maxLen - ext.length - 1)
            return name.take(prefixBudget) + "…" + ext
        }
        return name.take(maxOf(2, maxLen - 1)) + "…"
    }
}

object ByteSizeFormatter {
    fun format(bytes: Long): String {
        if (bytes < 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIdx = -1
        while (value >= 1024.0 && unitIdx < units.lastIndex) {
            value /= 1024.0
            unitIdx++
        }
        return if (value >= 100.0) {
            "${value.toLong()} ${units[unitIdx]}"
        } else {
            val tenths = ((value * 10.0).toLong()) / 10.0
            val formatted = if (tenths % 1.0 == 0.0) tenths.toLong().toString() else tenths.toString()
            "$formatted ${units[unitIdx]}"
        }
    }
}

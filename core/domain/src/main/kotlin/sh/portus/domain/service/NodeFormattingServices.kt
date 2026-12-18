package sh.portus.domain.service

import sh.portus.domain.model.FileKindClassifier
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField

object NodeSorter {
    fun filterAndSort(
        nodes: List<RemoteNode>,
        preferences: UserPreferences,
        query: String = "",
    ): List<RemoteNode> {
        val q = query.trim().lowercase()
        val filtered = nodes.filter { node ->
            val hiddenAllowed = preferences.showDotfiles || !node.isHidden
            val queryMatch = q.isEmpty() || node.name.lowercase().contains(q)
            hiddenAllowed && queryMatch
        }

        val comparator = Comparator<RemoteNode> { a, b ->
            if (preferences.foldersFirst && a.isNavigableDirectory != b.isNavigableDirectory) {
                return@Comparator if (a.isNavigableDirectory) -1 else 1
            }

            val base = when (preferences.sortField) {
                SortField.NAME -> a.name.compareTo(b.name, ignoreCase = true)
                SortField.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                SortField.MODIFIED -> a.modifiedAtEpochMillis.compareTo(b.modifiedAtEpochMillis)
                SortField.TYPE -> {
                    val extA = FileKindClassifier.extensionOf(a.name)
                    val extB = FileKindClassifier.extensionOf(b.name)
                    val byExt = extA.compareTo(extB, ignoreCase = true)
                    if (byExt != 0) byExt else a.name.compareTo(b.name, ignoreCase = true)
                }
            }

            val directed = if (preferences.sortDirection == SortDirection.ASCENDING) base else -base
            if (directed != 0) directed else a.name.compareTo(b.name, ignoreCase = true)
        }

        return filtered.sortedWith(comparator)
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

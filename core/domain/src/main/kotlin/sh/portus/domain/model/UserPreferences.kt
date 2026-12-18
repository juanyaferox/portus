package sh.portus.domain.model

@JvmInline
value class GridColumns(val value: Int) {
    init {
        require(value in MIN..MAX) { "GridColumns must be in $MIN..$MAX, was $value" }
    }

    fun stepIn(): GridColumns = of(value - 1)
    fun stepOut(): GridColumns = of(value + 1)

    companion object {
        const val MIN: Int = 1
        const val MAX: Int = 6
        val DEFAULT: GridColumns = GridColumns(1)

        fun of(raw: Int): GridColumns = GridColumns(raw.coerceIn(MIN, MAX))
    }
}

/**
 * How many SFTP transfers may run at the same time (previews are exempt: they always start immediately).
 */
@JvmInline
value class ConcurrentTransfers(val value: Int) {
    init {
        require(value in MIN..MAX) { "ConcurrentTransfers must be in $MIN..$MAX, was $value" }
    }

    companion object {
        const val MIN: Int = 1
        const val MAX: Int = 5
        val DEFAULT: ConcurrentTransfers = ConcurrentTransfers(3)

        fun of(raw: Int): ConcurrentTransfers = ConcurrentTransfers(raw.coerceIn(MIN, MAX))
    }
}

/**
 * Seconds Portus may stay in background before the optional biometric lock kicks in again.
 */
@JvmInline
value class LockGracePeriod(val seconds: Int) {
    init {
        require(seconds in ALLOWED) { "LockGracePeriod must be one of $ALLOWED, was $seconds" }
    }

    companion object {
        val ALLOWED: List<Int> = listOf(0, 30, 60, 300)
        val DEFAULT: LockGracePeriod = LockGracePeriod(30)

        fun of(raw: Int): LockGracePeriod = LockGracePeriod(ALLOWED.minBy { kotlin.math.abs(it - raw) })
    }
}

enum class ThemeMode {
    CARBON,
    SLATE,
    OLED,
    LIGHT,

    /** Follows the device dark/light setting (Carbon at night, Light by day). */
    SYSTEM,
}

enum class AccentColor {
    EMERALD,
    CYAN,
    INDIGO,
    VIOLET,
    AMBER,
    ROSE,
}

enum class CellDensity {
    COMPACT,
    COMFORTABLE,
    SPACIOUS,
}

enum class ThumbnailMode {
    ALWAYS,
    WIFI_ONLY,
    NEVER,
}

enum class SortField {
    NAME,
    SIZE,
    MODIFIED,
    TYPE,
}

enum class SortDirection {
    ASCENDING,
    DESCENDING;

    fun toggled(): SortDirection = if (this == ASCENDING) DESCENDING else ASCENDING
}

/**
 * Every user-tunable setting of Portus. Pure value object: adapters persist it, stores project it.
 */
data class UserPreferences(
    // Grid & listing
    val columns: GridColumns = GridColumns.DEFAULT,
    val showDotfiles: Boolean = true,
    val foldersFirst: Boolean = true,
    val sortField: SortField = SortField.NAME,
    val sortDirection: SortDirection = SortDirection.ASCENDING,

    // Cells
    val showSize: Boolean = true,
    val showPermissions: Boolean = true,
    val showExtensionBadge: Boolean = true,
    /** Number list rows and grid cells. */
    val showItemIndex: Boolean = true,
    val cellDensity: CellDensity = CellDensity.COMFORTABLE,
    val thumbnailMode: ThumbnailMode = ThumbnailMode.WIFI_ONLY,
    /** The kinds of file that show a thumbnail. */
    val thumbnailKinds: Set<ThumbnailKind> = ThumbnailKind.entries.toSet(),
    /** Files whose own thumbnail the user removed, by [thumbnailKeyOf]. */
    val hiddenThumbnails: Set<String> = emptySet(),

    // Appearance
    val themeMode: ThemeMode = ThemeMode.CARBON,
    val accentColor: AccentColor = AccentColor.EMERALD,

    // Viewer
    val inAppPreview: Boolean = true,

    // Transfers
    val maxConcurrentTransfers: ConcurrentTransfers = ConcurrentTransfers.DEFAULT,
    val autoRetryTransfers: Boolean = true,

    // Security
    val appLockEnabled: Boolean = false,
    val appLockGrace: LockGracePeriod = LockGracePeriod.DEFAULT,
)

/** Whether files of [kind] show thumbnails at all. */
fun UserPreferences.showsThumbnailsOf(kind: ThumbnailKind): Boolean =
    thumbnailMode != ThumbnailMode.NEVER && kind in thumbnailKinds

/** Whether the user removed the thumbnail of [path] on [hostId]. */
fun UserPreferences.hidesThumbnailOf(hostId: HostId, path: RemotePath): Boolean =
    thumbnailKeyOf(hostId, path) in hiddenThumbnails

/** One file on one host, as thumbnails are tracked and removed. */
fun thumbnailKeyOf(hostId: HostId, path: RemotePath): String = "${hostId.value}|${path.value}"

package sh.portus.presentation.browser

import sh.portus.presentation.common.countLabel
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.common.SortLabel
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.NameConflictUi
import sh.portus.presentation.viewer.ViewerPhoto

data class SessionTabUi(
    val hostId: String,
    val hostName: String,
    val isConnected: Boolean,
    val isActive: Boolean,
    val accentKey: String = "emerald",
)

/**
 * Whether the open tab's server can be browsed. Anything but [Connected] lists nothing: a folder
 * read before the connection dropped is never shown as if it were still there.
 */
sealed interface SessionLinkUi {
    data object Connected : SessionLinkUi

    /** Connecting, or reconnecting after the link dropped. */
    data object Connecting : SessionLinkUi

    /** The session was open and could not be reconnected, for [reason]. */
    data class Lost(val reason: UiMessage) : SessionLinkUi

    /** The connect never got through, for [reason]. */
    data class Failed(val reason: UiMessage) : SessionLinkUi
}

data class BreadcrumbSegmentUi(
    val label: String,
    val fullPath: String,
    val isCurrent: Boolean,
)

data class FileItemUi(
    val path: String,
    val fullName: String,
    val displayName: String,
    val kind: FileVisualKind,
    val extensionBadge: String?,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val symlinkTarget: String?,
    val isHidden: Boolean,
    val sizeFormatted: String,
    val sizeBytes: Long,
    val octalPermissions: String,
    val rwxPermissions: String,
    val modeBits: Int,
    val owner: String,
    val group: String,
    val modifiedAtEpochMillis: Long,
    val isSelected: Boolean,
    /** Local path of a cached thumbnail (images and PDFs), when thumbnails are enabled. */
    val thumbnailPath: String? = null,
    /** Only for what a search found in a subfolder: which one, from the open folder («2024/enero»). */
    val subfolder: String? = null,
)

data class ChmodEditorUi(
    val targetPaths: List<String>,
    val title: String,
    val pathSubtitle: String,
    val sizeFormatted: String?,
    val ownerDisplay: String?,
    val modifiedAtEpochMillis: Long?,
    val modeBits: Int,
    val octalDisplay: String,
    val rwxDisplay: String,
    val isSingleItem: Boolean,
    val isApplying: Boolean = false,
    val symlinkTarget: String? = null,
    /** Folders among [targetPaths] when the batch mixes files and folders; empty otherwise. */
    val directoryPaths: Set<String> = emptySet(),
    /** Mode applied to folders when [directoryPaths] is non-empty and differs from [octalDisplay]. */
    val directoryOctalDisplay: String? = null,
    /** There are folders among [targetPaths]: what they take has to be counted, on request. */
    val hasFolders: Boolean = false,
    /** That count, once asked for. */
    val folderSize: FolderSizeUi? = null,
) {
    fun hasBit(scopeRow: Int, permCol: Int): Boolean {
        val shift = when (scopeRow) {
            0 -> 6 // owner
            1 -> 3 // group
            else -> 0 // others
        }
        val mask = when (permCol) {
            0 -> 4 // read
            1 -> 2 // write
            else -> 1 // exec
        }
        return (modeBits and (mask shl shift)) != 0
    }
}

/** A search in the open folder and all inside it. */
data class SubfolderSearchUi(
    val isRunning: Boolean,
    /** Folders that could not be opened to look into. */
    val unreadableFolders: Int = 0,
    /** There are more than the ones listed. */
    val isCut: Boolean = false,
)

/** What the inspected items take, folders with all there is inside them. */
data class FolderSizeUi(
    val size: String,
    val files: Int,
    /** Folders that could not be opened: what they hold is not in [size]. */
    val unreadableFolders: Int,
    /** It is still going up. */
    val isCounting: Boolean,
)

enum class ClipboardMode {
    COPY,
    MOVE,
}

/** One item on the clipboard, as the listing showed it when it was copied or cut. */
data class ClipItemUi(val name: String, val sizeBytes: Long, val isDirectory: Boolean)

data class ClipboardUi(
    val sourceHostId: String,
    val paths: List<String>,
    val mode: ClipboardMode,
    val items: List<ClipItemUi> = paths.map { ClipItemUi(it.substringAfterLast('/'), -1L, isDirectory = false) },
    val sourceHostName: String = sourceHostId,
) {
    /** What is left on the clipboard without [gone]; null when nothing is. */
    fun without(gone: Set<String>): ClipboardUi? {
        val left = paths.zip(items).filterNot { (path, _) -> path in gone }
        return if (left.isEmpty()) null else copy(paths = left.map { it.first }, items = left.map { it.second })
    }
}

/**
 * What «Pegar» shows before anything is pasted (the CE1 sheet): copy or move, how many, where to
 * («host:/ruta»), their names on one line and the total (files by size, folders counted apart).
 * [throughPhoneFrom]: the other server they come from, by way of the phone; what was cut there
 * is copied, and [originalStays].
 */
data class PasteSheetUi(
    val isMove: Boolean,
    val count: Int,
    val destination: String,
    val names: String,
    val total: String,
    val throughPhoneFrom: String? = null,
    val originalStays: Boolean = false,
    /** What is left on the server's disk, when the files alone do not fit in it. */
    val shortOfSpace: String? = null,
)

fun pasteSheetOf(
    clipboard: ClipboardUi,
    hostName: String,
    folder: String,
    freeBytes: Long? = null,
    hostId: String = clipboard.sourceHostId,
): PasteSheetUi {
    val otherServer = clipboard.sourceHostId != hostId
    val isCut = clipboard.mode == ClipboardMode.MOVE
    val isMove = isCut && !otherServer
    val files = clipboard.items.filterNot { it.isDirectory }
    val folders = clipboard.items.count { it.isDirectory }
    val fileBytes = files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val bytes = ByteSizeFormatter.format(fileBytes)
    val total = when {
        folders == 0 -> bytes
        files.isEmpty() -> countLabel(folders, "carpeta", "carpetas")
        else -> "$bytes + ${countLabel(folders, "carpeta", "carpetas")}"
    }
    return PasteSheetUi(
        isMove = isMove,
        count = clipboard.items.size,
        destination = "$hostName:$folder",
        names = clipboard.items.joinToString(" · ") { it.name },
        total = total,
        throughPhoneFrom = clipboard.sourceHostName.takeIf { otherServer },
        originalStays = isCut && otherServer,
        shortOfSpace = freeBytes?.takeIf { !isMove && fileBytes > it }?.let(ByteSizeFormatter::format),
    )
}

/** A saved host offered by the "+" chip to open another simultaneous session. */
data class HostPickUi(
    val hostId: String,
    val name: String,
    val addressDisplay: String,
    val accentKey: String,
    val isConnected: Boolean,
)

data class BookmarkItemUi(
    val id: String,
    val label: String,
    val path: String,
    val isCurrent: Boolean,
)

data class BookmarksSheetUi(
    val hostName: String,
    val bookmarks: List<BookmarkItemUi>,
    val currentPath: String,
    val currentIsBookmarked: Boolean,
)

sealed interface BrowserDialogUi {
    /** Asks for a name on the server and stays open until it takes it: [error] is why it did not. */
    sealed interface Naming : BrowserDialogUi {
        val isSending: Boolean
        val error: UiMessage?
        fun with(isSending: Boolean, error: UiMessage?): Naming
    }

    data class CreateFolder(
        val name: String = "",
        override val isSending: Boolean = false,
        override val error: UiMessage? = null,
    ) : Naming {
        override fun with(isSending: Boolean, error: UiMessage?) = copy(isSending = isSending, error = error)
    }

    /** «Archivo vacío»: the name of a new empty file in this folder. */
    data class CreateFile(
        val name: String = "",
        override val isSending: Boolean = false,
        override val error: UiMessage? = null,
    ) : Naming {
        override fun with(isSending: Boolean, error: UiMessage?) = copy(isSending = isSending, error = error)
    }

    data class Rename(
        val targetPath: String,
        val currentName: String,
        val newName: String,
        override val isSending: Boolean = false,
        override val error: UiMessage? = null,
    ) : Naming {
        override fun with(isSending: Boolean, error: UiMessage?) = copy(isSending = isSending, error = error)
    }
    data class DeleteConfirm(val paths: List<String>, val displayNames: List<String>) : BrowserDialogUi
    data class EditPath(val rawPath: String) : BrowserDialogUi
    data class AddBookmark(val path: String, val label: String) : BrowserDialogUi

    /** Closing a session would cancel its running transfers. */
    data class ConfirmDisconnect(val hostId: String, val hostName: String, val activeTransfers: Int) : BrowserDialogUi
}

data class BrowserState(
    val tabs: List<SessionTabUi> = emptyList(),
    val activeHostId: String? = null,
    val currentPath: String = "/",
    val defaultPath: String = "/",
    val canNavigateBack: Boolean = false,
    val breadcrumbs: List<BreadcrumbSegmentUi> = emptyList(),
    val items: List<FileItemUi> = emptyList(),
    val totalCount: Int = 0,
    val hiddenCount: Int = 0,
    val gridColumns: Int = 1,
    val showDotfiles: Boolean = true,
    val showSize: Boolean = true,
    val showPermissions: Boolean = true,
    val showExtensionBadge: Boolean = true,
    /** Number list rows and grid cells; off shows the type in lists. */
    val showItemIndex: Boolean = true,
    val density: DensityVariant = DensityVariant.COMFORTABLE,
    val thumbnailsEnabled: Boolean = true,
    /** What the selection menu offers for thumbnails; null when no selected file has one to change. */
    val selectionThumbnails: SelectionThumbnails? = null,
    val sortLabel: SortLabel = SortLabel.NAME_ASC,
    val searchOpen: Boolean = false,
    val searchQuery: String = "",
    /** [searchQuery] is being looked for (or was) in the subfolders too, and [items] is what there is of it. */
    val subfolderSearch: SubfolderSearchUi? = null,
    val selectionMode: Boolean = false,
    /** The «+» bar holds the dock (Subir · Carpeta · Pegar · Más); never together with selection. */
    val addBarOpen: Boolean = false,
    /** «Pegar» was pressed: the sheet with what will be pasted is up. */
    val pasteSheetOpen: Boolean = false,
    val selectedPaths: Set<String> = emptySet(),
    val clipboard: ClipboardUi? = null,
    /** Some of what was going to be pasted is already in the folder: what to do with it is being asked. */
    val pasteConflict: NameConflictUi? = null,
    val inspector: ChmodEditorUi? = null,
    val dialog: BrowserDialogUi? = null,
    val hostPicker: List<HostPickUi>? = null,
    val bookmarksSheet: BookmarksSheetUi? = null,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isMutating: Boolean = false,
    /** Folder currently being opened (navigation or tab load); null when settled or only refreshing. */
    val openingPath: String? = null,
    /** Discreet explorer strip label while a remote mutation runs («Borrando 3…», «Copiando 2…»). */
    val activeOperation: String? = null,
    val errorMessage: UiMessage? = null,
    val link: SessionLinkUi = SessionLinkUi.Connected,
    /** What is left on the disk of the open folder; null while unknown or if the server does not say. */
    val freeBytes: Long? = null,
) {
    val freeSpace: String? get() = freeBytes?.let(ByteSizeFormatter::format)
    val hasActiveSession: Boolean get() = activeHostId != null

    /** There is a tab and its server is connected: its folder can be shown and acted on. */
    val canBrowse: Boolean get() = hasActiveSession && link == SessionLinkUi.Connected
    val selectedCount: Int get() = selectedPaths.size
    val canPasteHere: Boolean get() = clipboard != null && activeHostId != null

    /** The paste sheet, while it is open and there is something to paste here. */
    val pasteSheet: PasteSheetUi?
        get() = clipboard?.takeIf { pasteSheetOpen && canPasteHere }
            ?.let { pasteSheetOf(it, activeHostName ?: "", currentPath, freeBytes, activeHostId!!) }
    val isAtDefaultPath: Boolean get() = currentPath == defaultPath

    /** The folder above exists: false only at the root. */
    val canNavigateUp: Boolean get() = currentPath != "/"
    val activeHostName: String? get() = tabs.firstOrNull { it.hostId == activeHostId }?.hostName

    /** Display name of [openingPath] (e.g. «www» or «/»), or null when no folder is opening. */
    val openingName: String? get() = openingPath?.let { it.substringAfterLast('/').ifEmpty { "/" } }
}

/** What the integrated viewer should open (presentation-level, no Android types). */
sealed interface ViewerRequest {
    val hostId: String
    val remotePath: String
    val fileName: String
    val sizeBytes: Long

    data class Text(
        override val hostId: String,
        override val remotePath: String,
        override val fileName: String,
        override val sizeBytes: Long,
    ) : ViewerRequest

    data class Image(
        override val hostId: String,
        override val remotePath: String,
        override val fileName: String,
        override val sizeBytes: Long,
        /** The images of the folder as it is sorted and filtered, this one included. */
        val photos: List<ViewerPhoto>,
    ) : ViewerRequest

    data class Pdf(
        override val hostId: String,
        override val remotePath: String,
        override val fileName: String,
        override val sizeBytes: Long,
    ) : ViewerRequest
}

/** The selection menu's thumbnail action: some selected file still shows one, or all had theirs removed. */
enum class SelectionThumbnails { REMOVE, RESTORE }

sealed interface BrowserIntent {
    data class ActivateHost(val hostId: String) : BrowserIntent
    data class CloseSessionTab(val hostId: String) : BrowserIntent
    data class NavigateToPath(val path: String) : BrowserIntent
    data object NavigateBack : BrowserIntent
    data object NavigateUp : BrowserIntent
    data object NavigateToDefaultPath : BrowserIntent
    data object Refresh : BrowserIntent

    /** Connect the open tab's server again, after its connection dropped or failed. */
    data object Reconnect : BrowserIntent

    data class ClickItem(val path: String) : BrowserIntent
    data class LongPressItem(val path: String) : BrowserIntent
    data class DownloadPaths(val paths: List<String>) : BrowserIntent
    data class OpenWithExternalApp(val path: String) : BrowserIntent

    data object ToggleSearch : BrowserIntent
    data class UpdateSearchQuery(val query: String) : BrowserIntent
    data object ClearSearch : BrowserIntent

    /** Looks for the query in all the folders inside the open one too. */
    data object SearchSubfolders : BrowserIntent

    /** Leaves that search at what it has found. */
    data object StopSubfolderSearch : BrowserIntent

    data object ToggleDotfiles : BrowserIntent
    data object CycleSort : BrowserIntent
    data class SelectSort(val sort: SortLabel) : BrowserIntent
    data class SetGridColumns(val columns: Int) : BrowserIntent
    data object CycleGridColumns : BrowserIntent
    data object PinchZoomIn : BrowserIntent
    data object PinchZoomOut : BrowserIntent

    /** Removes ([hidden]) or brings back the thumbnails of [paths]; the selection ends. */
    data class SetThumbnailsHidden(val paths: List<String>, val hidden: Boolean) : BrowserIntent

    data object ToggleSelectionMode : BrowserIntent
    data object SelectAll : BrowserIntent
    data object ClearSelection : BrowserIntent

    data object OpenCreateFolder : BrowserIntent
    data object OpenCreateFile : BrowserIntent

    /** The «+»: the dock turns into the bar of things to add here. */
    data object OpenAddBar : BrowserIntent
    data object CloseAddBar : BrowserIntent

    /** «Pegar»: shows what will be pasted here first; the sheet's «Pegar aquí» is PasteClipboard. */
    data object OpenPasteSheet : BrowserIntent

    /** The sheet's ×: closes it and keeps the clipboard for another folder. */
    data object DismissPasteSheet : BrowserIntent
    data object OpenEditPath : BrowserIntent
    data object OpenAddBookmark : BrowserIntent
    data class OpenRename(val path: String) : BrowserIntent
    data class OpenDeleteConfirm(val paths: List<String>) : BrowserIntent
    data class OpenChmodBatch(val paths: List<String>) : BrowserIntent
    data class UpdateDialogInput(val value: String) : BrowserIntent
    data object ConfirmDialog : BrowserIntent
    data object DismissDialog : BrowserIntent

    data class ToggleChmodBit(val scopeRow: Int, val permCol: Int) : BrowserIntent
    data object ApplyChmod : BrowserIntent
    data object DismissInspector : BrowserIntent

    /** «Calcular»: counts what the inspected folders take until it ends or the sheet closes. */
    data object MeasureInspected : BrowserIntent
    data class CopyPath(val path: String) : BrowserIntent

    data class StageClipboard(val paths: List<String>, val mode: ClipboardMode) : BrowserIntent
    data object PasteClipboard : BrowserIntent
    data class ResolvePasteConflict(val choice: ConflictChoice) : BrowserIntent

    /** Pastes nothing and keeps the clipboard. */
    data object DismissPasteConflict : BrowserIntent
    data object CancelClipboard : BrowserIntent

    data object OpenHostPicker : BrowserIntent
    data object DismissHostPicker : BrowserIntent
    data class PickHost(val hostId: String) : BrowserIntent

    data object OpenBookmarks : BrowserIntent
    data object DismissBookmarks : BrowserIntent
    data class OpenBookmark(val path: String) : BrowserIntent
    data class RemoveBookmark(val bookmarkId: String) : BrowserIntent

    data class LocalFileOpened(val absolutePath: String) : BrowserIntent
}

sealed interface BrowserEffect {
    data class ShowMessage(val message: UiMessage) : BrowserEffect
    data class OpenLocalFile(
        val absolutePath: String,
        val fileName: String,
        val mimeType: String,
    ) : BrowserEffect
    data class OpenViewer(val request: ViewerRequest) : BrowserEffect

    /** Connect (through the hosts flow, so TOFU prompts keep working) and activate the tab. */
    data class ConnectHost(val hostId: String) : BrowserEffect
    data class CopyToClipboard(val label: String, val text: String) : BrowserEffect
    data object NavigateToHosts : BrowserEffect
}

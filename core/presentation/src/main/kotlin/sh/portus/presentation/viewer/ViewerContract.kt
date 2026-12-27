package sh.portus.presentation.viewer

import sh.portus.presentation.common.UiMessage

enum class ViewerWindow {
    HEAD,
    TAIL,
}

/** One display line. Very long lines are split; continuation chunks have no line number. */
data class TextLineUi(
    val number: Int?,
    val text: String,
)

/** A match that reaches the end of its display line goes on, past [end], at the start of the next piece. */
data class TextMatchUi(
    val line: Int,
    val start: Int,
    val end: Int,
)

/** An image of the open folder, in the order the folder shows them. */
data class ViewerPhoto(
    val remotePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val thumbnailPath: String? = null,
    /** The whole image, once this viewer has downloaded it. */
    val localPath: String? = null,
)

sealed interface ViewerContentUi {
    val hostId: String
    val remotePath: String
    val fileName: String

    data class Text(
        override val hostId: String,
        override val remotePath: String,
        override val fileName: String,
        val isLoading: Boolean = true,
        val lines: List<TextLineUi> = emptyList(),
        val language: SyntaxLanguage = SyntaxLanguage.PLAIN,
        val sizeLabel: String = "",
        /** "Últimos 1 MB de 230 MB" when only a slice of the file is shown. */
        val windowLabel: String? = null,
        val window: ViewerWindow = ViewerWindow.HEAD,
        val canSwitchWindow: Boolean = false,
        val isBinary: Boolean = false,
        val charset: String = "UTF-8",
        val wrapLines: Boolean = true,
        val showLineNumbers: Boolean = true,
        val fontScale: Float = 1f,
        val searchOpen: Boolean = false,
        val searchQuery: String = "",
        val isSearching: Boolean = false,
        val matches: List<TextMatchUi> = emptyList(),
        val currentMatch: Int = -1,
        val error: UiMessage? = null,
        /** The whole file is here, and would be written the way it is. */
        val canEdit: Boolean = false,
        /** «Editar» was tapped, and the server is being asked whether it takes changes. */
        val isOpeningEditor: Boolean = false,
        val editor: TextEditorUi? = null,
    ) : ViewerContentUi {
        /** A tail slice starts mid-file, so numbering from 1 would be false. */
        val canShowLineNumbers: Boolean get() = window != ViewerWindow.TAIL
        val showsLineNumbers: Boolean get() = showLineNumbers && canShowLineNumbers

        val matchLabel: String
            get() = when {
                searchQuery.isBlank() || (isSearching && matches.isEmpty()) -> ""
                matches.isEmpty() -> "0/0"
                else -> "${currentMatch + 1}/${matches.size}${if (matches.size >= MAX_MATCHES) "+" else ""}"
            }

        companion object {
            const val MAX_MATCHES = 5_000
        }
    }

    /**
     * A file shown from the preview cache once it is downloaded through the transfer queue (with
     * live progress): images are decoded and PDFs rendered page by page on the device.
     */
    data class Media(
        override val hostId: String,
        override val remotePath: String,
        override val fileName: String,
        val kind: MediaKind,
        val sizeLabel: String,
        val mimeType: String,
        val localPath: String? = null,
        val progress: Float? = null,
        val progressLabel: String? = null,
        val error: UiMessage? = null,
        /** The images one swipe apart, this one included; empty when it was opened on its own. */
        val photos: List<ViewerPhoto> = emptyList(),
    ) : ViewerContentUi {
        val isReady: Boolean get() = localPath != null
        val photoIndex: Int get() = photos.indexOfFirst { it.remotePath == remotePath }
    }
}

/** A text being edited. The draft lives here and not in what the screen saves of its own: a whole file does not fit there. */
data class TextEditorUi(
    val original: String,
    val draft: String = original,
    val cursor: Int = 0,
    val isSaving: Boolean = false,
    val saveError: UiMessage? = null,
    val prompt: EditorPromptUi? = null,
) {
    val hasChanges: Boolean get() = draft != original
}

sealed interface EditorPromptUi {
    data object UnsavedChanges : EditorPromptUi

    /** Someone else changed the file since it was opened; this is what the server has now. */
    data class RemoteConflict(val sizeLabel: String, val modifiedAtEpochMillis: Long) : EditorPromptUi
}

enum class MediaKind {
    IMAGE,
    PDF,
}

data class ViewerState(
    val content: ViewerContentUi? = null,
) {
    val isOpen: Boolean get() = content != null
}

sealed interface ViewerIntent {
    data class OpenText(val hostId: String, val remotePath: String, val fileName: String, val sizeBytes: Long) : ViewerIntent
    data class OpenImage(
        val hostId: String,
        val remotePath: String,
        val fileName: String,
        val sizeBytes: Long,
        val photos: List<ViewerPhoto> = emptyList(),
    ) : ViewerIntent
    data class OpenPdf(val hostId: String, val remotePath: String, val fileName: String, val sizeBytes: Long) : ViewerIntent
    /** The photo at [index] is the one on screen now. */
    data class ShowPhoto(val index: Int) : ViewerIntent
    data object Close : ViewerIntent

    data object ToggleWrap : ViewerIntent
    data object ToggleLineNumbers : ViewerIntent
    data object ZoomIn : ViewerIntent
    data object ZoomOut : ViewerIntent
    data object ToggleSearch : ViewerIntent
    /** [fromLine]: the first line on screen, so that the search lands near it. */
    data class UpdateSearch(val query: String, val fromLine: Int) : ViewerIntent
    data object NextMatch : ViewerIntent
    data object PreviousMatch : ViewerIntent
    data class SwitchWindow(val window: ViewerWindow) : ViewerIntent
    data object Reload : ViewerIntent

    /** [fromLine]: the first line on screen, where the cursor goes. */
    data class Edit(val fromLine: Int) : ViewerIntent
    data class UpdateDraft(val text: String, val cursor: Int) : ViewerIntent

    /** [replace]: also if someone else changed the file (the answer to [EditorPromptUi.RemoteConflict]). */
    data class SaveDraft(val replace: Boolean = false) : ViewerIntent
    data object DiscardDraft : ViewerIntent
    data object LeaveEditor : ViewerIntent
    data object KeepEditing : ViewerIntent

    data object OpenExternally : ViewerIntent
    data object Download : ViewerIntent
    data object Share : ViewerIntent
    data object CopyPath : ViewerIntent
    data object CopyContent : ViewerIntent
}

sealed interface ViewerEffect {
    data class OpenLocalFile(val absolutePath: String, val fileName: String, val mimeType: String) : ViewerEffect
    data class ShareLocalFile(val absolutePath: String, val fileName: String, val mimeType: String) : ViewerEffect
    /** [done] is told once the clipboard takes the text. */
    data class CopyToClipboard(val label: String, val text: String, val done: UiMessage) : ViewerEffect
    data class ScrollToLine(val line: Int, val column: Int = 0) : ViewerEffect
    data class FileSaved(val fileName: String) : ViewerEffect
    data class ShowMessage(val message: UiMessage) : ViewerEffect
}

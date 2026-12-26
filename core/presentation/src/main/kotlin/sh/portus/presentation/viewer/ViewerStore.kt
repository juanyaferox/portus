package sh.portus.presentation.viewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.EditableText
import sh.portus.domain.model.HostId
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SaveTextResult
import sh.portus.domain.model.TextLanguage
import sh.portus.domain.model.TextPreview
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.EditRemoteTextUseCase
import sh.portus.domain.port.inbound.PreviewRemoteFileUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.domain.service.MimeTypeResolver
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.transfers.TransferBatches
import sh.portus.presentation.common.formatSpeed
import sh.portus.presentation.common.toUiMessage

fun interface ViewerStoreFactory {
    fun create(scope: CoroutineScope): ViewerStore
}

/**
 * Integrated viewer:
 * - Text: streamed by byte range (head or tail), searchable, wrap/line-number/zoom toggles.
 * - Image / PDF: cached through the transfer queue with live progress, then shown in-app (zoomable
 *   image or PDF pages rendered by the UI). The images of the folder are one swipe apart; at most the
 *   next one is fetched ahead.
 *
 * A whole text file can also be edited: its draft stays here until it is saved or discarded.
 */
class ViewerStore(
    private val preview: PreviewRemoteFileUseCase,
    private val editText: EditRemoteTextUseCase,
    private val transfers: TransferRemoteFileUseCase,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val networkMonitor: NetworkMonitor,
) {
    /** A file on its way to the preview cache; [id] while the transfer queue holds it. */
    private class MediaFetch(val remotePath: String) {
        var id: TransferId? = null
        var job: Job? = null
    }

    private val _state = MutableStateFlow(ViewerState())
    val state: StateFlow<ViewerState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<ViewerEffect>(extraBufferCapacity = 16)

    /** A download is told when it is saved; a big one also while it runs. */
    private val downloadBatches = TransferBatches(transfers.tasks, scope)
    val effects: SharedFlow<ViewerEffect> = _effects.asSharedFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var shownFetch: MediaFetch? = null
    private var nextFetch: MediaFetch? = null
    private var externalOpenId: TransferId? = null
    private var rawText: String = ""

    /** How [rawText] is written, to save it the same way; null when it cannot be edited. */
    private var editable: EditableText? = null

    init {
        scope.launch {
            transfers.openReadyEvents.collect { event ->
                if (event.transferId == externalOpenId) {
                    externalOpenId = null
                    _effects.emit(
                        ViewerEffect.OpenLocalFile(
                            absolutePath = event.localFile.absolutePath,
                            fileName = event.localFile.fileName,
                            mimeType = event.localFile.mimeType,
                        ),
                    )
                }
            }
        }
    }

    fun dispatch(intent: ViewerIntent) {
        when (intent) {
            is ViewerIntent.OpenText -> openText(intent)
            is ViewerIntent.OpenImage -> openImage(intent)
            is ViewerIntent.OpenPdf -> showMedia(
                mediaOf(intent.hostId, intent.remotePath, intent.fileName, intent.sizeBytes, MediaKind.PDF),
                intent.sizeBytes,
            )
            is ViewerIntent.ShowPhoto -> showPhoto(intent.index)
            ViewerIntent.Close -> close()

            ViewerIntent.ToggleWrap -> updateText { copy(wrapLines = !wrapLines) }
            ViewerIntent.ToggleLineNumbers -> updateText { copy(showLineNumbers = !showLineNumbers) }
            ViewerIntent.ZoomIn -> updateText { copy(fontScale = (fontScale + FONT_STEP).coerceAtMost(MAX_FONT_SCALE)) }
            ViewerIntent.ZoomOut -> updateText { copy(fontScale = (fontScale - FONT_STEP).coerceAtLeast(MIN_FONT_SCALE)) }
            ViewerIntent.ToggleSearch -> {
                searchJob?.cancel()
                updateText {
                    if (searchOpen) copy(searchOpen = false, searchQuery = "", isSearching = false, matches = emptyList(), currentMatch = -1)
                    else copy(searchOpen = true)
                }
            }
            is ViewerIntent.UpdateSearch -> search(intent.query, intent.fromLine)
            ViewerIntent.NextMatch -> stepMatch(+1)
            ViewerIntent.PreviousMatch -> stepMatch(-1)
            is ViewerIntent.SwitchWindow -> (_state.value.content as? ViewerContentUi.Text)?.let { loadText(it, intent.window) }
            ViewerIntent.Reload -> when (val content = _state.value.content) {
                is ViewerContentUi.Text -> loadText(content, content.window)
                is ViewerContentUi.Media -> showMedia(content.copy(localPath = null), sizeBytes = -1L)
                null -> Unit
            }

            is ViewerIntent.Edit -> openEditor(intent.fromLine)
            is ViewerIntent.UpdateDraft -> updateEditor { copy(draft = intent.text, cursor = intent.cursor) }
            is ViewerIntent.SaveDraft -> saveDraft(intent.replace)
            ViewerIntent.DiscardDraft -> updateText { copy(editor = editor?.takeIf { it.isSaving }) }
            ViewerIntent.LeaveEditor -> leaveEditor()
            ViewerIntent.KeepEditing -> updateEditor { copy(prompt = null) }

            ViewerIntent.OpenExternally -> openExternally()
            ViewerIntent.Download -> download()
            ViewerIntent.Share -> share()
            ViewerIntent.CopyPath -> _state.value.content?.let { content ->
                copy("Ruta", content.remotePath, done = UiMessage.PathCopied)
            }
            ViewerIntent.CopyContent -> (_state.value.content as? ViewerContentUi.Text)?.let { content ->
                if (!content.isBinary && rawText.isNotEmpty()) copyContent(content)
            }
        }
    }

    // ----------------------------------------------------------------------------------------- text

    private fun openText(intent: ViewerIntent.OpenText) {
        resetJobs()
        val initial = ViewerContentUi.Text(
            hostId = intent.hostId,
            remotePath = intent.remotePath,
            fileName = intent.fileName,
            sizeLabel = if (intent.sizeBytes >= 0L) ByteSizeFormatter.format(intent.sizeBytes) else "",
            language = PreviewClassifier.languageOf(intent.fileName).toSyntax(),
        )
        _state.value = ViewerState(initial)
        val window = if (PreviewClassifier.defaultWindowFor(intent.fileName) == PreviewWindow.TAIL) ViewerWindow.TAIL else ViewerWindow.HEAD
        loadText(initial, window)
    }

    private fun loadText(content: ViewerContentUi.Text, window: ViewerWindow) {
        loadJob?.cancel()
        updateText { copy(isLoading = true, error = null, window = window, isOpeningEditor = false) }
        loadJob = scope.launch { readText(content, window) }
    }

    private suspend fun readText(content: ViewerContentUi.Text, window: ViewerWindow) {
        val domainWindow = if (window == ViewerWindow.TAIL) PreviewWindow.TAIL else PreviewWindow.HEAD
        when (val res = preview.loadText(HostId(content.hostId), RemotePath.of(content.remotePath), domainWindow)) {
            is DomainResult.Failure -> updateText { copy(isLoading = false, error = res.error.toUiMessage(), canEdit = false) }
            is DomainResult.Success -> applyPreview(res.value, previousWindow = content.window)
        }
    }

    private suspend fun applyPreview(preview: TextPreview, previousWindow: ViewerWindow) {
        val lines = if (preview.isBinary) emptyList() else withContext(dispatchers.default) { splitDisplayLines(preview.text) }
        val before = _state.value.content as? ViewerContentUi.Text ?: return
        searchJob?.cancel()
        rawText = if (preview.isBinary) "" else preview.text
        editable = preview.editable
        val window = if (preview.window == PreviewWindow.TAIL) ViewerWindow.TAIL else ViewerWindow.HEAD
        // The end of a file opens at its last line and its beginning at the first; reloading stays in place.
        val landing = when {
            window == ViewerWindow.TAIL -> lines.lastIndex.coerceAtLeast(0)
            previousWindow == ViewerWindow.TAIL -> 0
            else -> null
        }
        val windowLabel = if (preview.isTruncated) {
            val shown = ByteSizeFormatter.format(preview.windowBytes)
            val total = ByteSizeFormatter.format(preview.totalBytes)
            if (preview.window == PreviewWindow.TAIL) "Últimos $shown de $total" else "Primeros $shown de $total"
        } else {
            null
        }
        updateText {
            copy(
                isLoading = false,
                lines = lines,
                language = preview.language.toSyntax(),
                sizeLabel = ByteSizeFormatter.format(preview.totalBytes),
                windowLabel = windowLabel,
                window = window,
                canSwitchWindow = preview.isTruncated,
                isBinary = preview.isBinary,
                charset = preview.charsetName,
                matches = emptyList(),
                currentMatch = -1,
                error = null,
                canEdit = preview.editable != null,
            )
        }
        if (landing != null) _effects.emit(ViewerEffect.ScrollToLine(landing))
        if (before.searchQuery.isNotBlank()) {
            search(before.searchQuery, fromLine = landing ?: before.matches.getOrNull(before.currentMatch)?.line ?: 0)
        }
    }

    private fun search(query: String, fromLine: Int) {
        val text = _state.value.content as? ViewerContentUi.Text ?: return
        searchJob?.cancel()
        updateText { copy(searchOpen = true, searchQuery = query, isSearching = true) }
        searchJob = scope.launch {
            val matches = withContext(dispatchers.default) { computeMatches(text.lines, query, fromLine) { ensureActive() } }
            val below = matches.indexOfFirst { it.line >= fromLine }
            val current = if (below >= 0) below else matches.lastIndex
            updateText { copy(isSearching = false, matches = matches, currentMatch = current) }
            if (current >= 0) _effects.emit(ViewerEffect.ScrollToLine(matches[current].line, matches[current].start))
        }
    }

    private fun stepMatch(delta: Int) {
        val text = _state.value.content as? ViewerContentUi.Text ?: return
        if (text.matches.isEmpty()) return
        val next = ((text.currentMatch + delta) % text.matches.size + text.matches.size) % text.matches.size
        updateText { copy(currentMatch = next) }
        scope.launch { _effects.emit(ViewerEffect.ScrollToLine(text.matches[next].line, text.matches[next].start)) }
    }

    // ------------------------------------------------------------------------------------- editing

    private fun openEditor(fromLine: Int) {
        val content = _state.value.content as? ViewerContentUi.Text ?: return
        if (!content.canEdit || content.isLoading || content.isOpeningEditor || content.editor != null) return
        updateText { copy(isOpeningEditor = true) }
        loadJob = scope.launch {
            // Asked before writing anything: a refusal after it would be for nothing.
            val writable = editText.checkWritable(HostId(content.hostId), RemotePath.of(content.remotePath))
            updateText { copy(isOpeningEditor = false) }
            when (writable) {
                is DomainResult.Failure -> _effects.emit(ViewerEffect.ShowMessage(writable.error.toUiMessage()))
                is DomainResult.Success -> {
                    if (content.searchOpen) dispatch(ViewerIntent.ToggleSearch)
                    updateText { copy(editor = TextEditorUi(original = rawText, cursor = startOf(content.lines, fromLine))) }
                }
            }
        }
    }

    /** Where the display line [index] starts in [rawText]; the pieces of a long line, where the whole line does. */
    private fun startOf(lines: List<TextLineUi>, index: Int): Int {
        val number = lines.take(index + 1).lastOrNull { it.number != null }?.number ?: 1
        var start = 0
        repeat(number - 1) { start = rawText.indexOf('\n', start) + 1 }
        return start
    }

    private fun saveDraft(replace: Boolean) {
        val content = _state.value.content as? ViewerContentUi.Text ?: return
        val editor = content.editor?.takeIf { it.hasChanges && !it.isSaving } ?: return
        val opened = editable ?: return
        updateEditor { copy(isSaving = true, saveError = null, prompt = null) }
        loadJob = scope.launch {
            val saved = editText.saveText(HostId(content.hostId), RemotePath.of(content.remotePath), editor.draft, opened, replace)
            when (val result = saved.getOrNull()) {
                null -> updateEditor { copy(isSaving = false, saveError = saved.errorOrNull()?.toUiMessage()) }
                is SaveTextResult.Conflict -> updateEditor {
                    val current = result.current
                    val conflict = EditorPromptUi.RemoteConflict(ByteSizeFormatter.format(current.sizeBytes), current.modifiedAtEpochMillis)
                    copy(isSaving = false, prompt = conflict)
                }
                SaveTextResult.Saved -> {
                    _effects.emit(ViewerEffect.FileSaved(content.fileName))
                    // Read again, not taken from the draft: the next edit starts from what the server has.
                    readText(content, content.window)
                    updateText { copy(editor = null) }
                }
            }
        }
    }

    private fun leaveEditor() = updateText {
        when {
            editor == null || editor.isSaving -> this
            editor.hasChanges -> copy(editor = editor.copy(prompt = EditorPromptUi.UnsavedChanges))
            else -> copy(editor = null)
        }
    }

    private fun updateEditor(block: TextEditorUi.() -> TextEditorUi) = updateText { copy(editor = editor?.block()) }

    // ------------------------------------------------------------------------------- image and pdf

    private fun openImage(intent: ViewerIntent.OpenImage) {
        resetJobs()
        showMedia(
            mediaOf(intent.hostId, intent.remotePath, intent.fileName, intent.sizeBytes, MediaKind.IMAGE).copy(photos = intent.photos),
            intent.sizeBytes,
        )
    }

    private fun showPhoto(index: Int) {
        val shown = _state.value.content as? ViewerContentUi.Media ?: return
        val photo = shown.photos.getOrNull(index)?.takeIf { it.remotePath != shown.remotePath } ?: return
        showMedia(
            mediaOf(shown.hostId, photo.remotePath, photo.fileName, photo.sizeBytes, MediaKind.IMAGE)
                .copy(photos = shown.photos, localPath = photo.localPath),
            photo.sizeBytes,
        )
    }

    private fun mediaOf(hostId: String, remotePath: String, fileName: String, sizeBytes: Long, kind: MediaKind) =
        ViewerContentUi.Media(
            hostId = hostId,
            remotePath = remotePath,
            fileName = fileName,
            kind = kind,
            sizeLabel = if (sizeBytes >= 0L) ByteSizeFormatter.format(sizeBytes) else "",
            mimeType = MimeTypeResolver.resolve(fileName),
        )

    /** Shows [media]: at once if it is on the phone, else once its download ends, which may have begun ahead. */
    private fun showMedia(media: ViewerContentUi.Media, sizeBytes: Long) {
        val ahead = nextFetch?.takeIf { it.remotePath == media.remotePath && it.id != null }
        if (ahead != null) nextFetch = null
        resetJobs()
        if (media.localPath != null) {
            _state.value = ViewerState(media)
            fetchNextPhoto()
            return
        }
        _state.value = ViewerState(media.copy(progress = 0f, progressLabel = "Conectando…", error = null))
        shownFetch = ahead ?: fetchMedia(media.hostId, media.remotePath, sizeBytes)
    }

    /** The photo after the one on screen, before the finger asks for it. It is a guess: mobile data does not pay for it. */
    private fun fetchNextPhoto() {
        val shown = _state.value.content as? ViewerContentUi.Media ?: return
        val next = shown.photos.getOrNull(shown.photoIndex + 1)?.takeIf { it.localPath == null } ?: return
        val network = networkMonitor.status.value
        if (network.isOnline && !network.isMetered) nextFetch = fetchMedia(shown.hostId, next.remotePath, next.sizeBytes)
    }

    private fun fetchMedia(hostId: String, remotePath: String, sizeBytes: Long): MediaFetch {
        val fetch = MediaFetch(remotePath)
        fetch.job = scope.launch {
            when (val res = transfers.enqueueOpenFile(HostId(hostId), RemotePath.of(remotePath), sizeBytes)) {
                is DomainResult.Failure -> updateShown(remotePath) { copy(error = res.error.toUiMessage(), progress = null, progressLabel = null) }
                is DomainResult.Success -> {
                    fetch.id = res.value
                    transfers.tasks.first { tasks ->
                        val task = tasks.firstOrNull { it.id == res.value } ?: return@first false
                        onFetchProgress(fetch, task)
                        task.isFinished
                    }
                }
            }
        }
        return fetch
    }

    private fun onFetchProgress(fetch: MediaFetch, task: TransferTask) {
        val remotePath = fetch.remotePath
        when (val s = task.state) {
            // Previews are single files: only folder archives prepare.
            TransferState.Queued, is TransferState.Preparing -> updateShown(remotePath) { copy(progressLabel = "En cola…") }
            is TransferState.Running -> updateShown(remotePath) {
                val speed = if (s.bytesPerSecond > 0L) " · ${formatSpeed(s.bytesPerSecond)}" else ""
                copy(
                    progress = task.progressFraction,
                    progressLabel = if (s.totalBytes > 0L) {
                        "${ByteSizeFormatter.format(s.bytesTransferred)} / ${ByteSizeFormatter.format(s.totalBytes)}$speed"
                    } else {
                        "Descargando…"
                    },
                    sizeLabel = if (s.totalBytes > 0L) ByteSizeFormatter.format(s.totalBytes) else sizeLabel,
                )
            }
            is TransferState.Retrying -> updateShown(remotePath) { copy(progressLabel = "Reconectando…") }
            is TransferState.Paused -> updateShown(remotePath) { copy(progressLabel = "En pausa") }
            is TransferState.Completed -> s.localFile?.let { local ->
                updateMedia {
                    copy(photos = photos.map { if (it.remotePath == remotePath) it.copy(localPath = local.absolutePath) else it })
                }
                updateShown(remotePath) {
                    copy(
                        localPath = local.absolutePath,
                        mimeType = local.mimeType,
                        sizeLabel = ByteSizeFormatter.format(local.sizeBytes),
                        progress = 1f,
                        progressLabel = null,
                    )
                }
                // Shown in-app: keep the transfer queue free of preview clutter.
                transfers.dismissTransfer(task.id)
                fetch.id = null
                if (isShown(remotePath)) {
                    transfers.notifyLocalFileOpened(local.absolutePath)
                    fetchNextPhoto()
                }
            }
            is TransferState.Failed -> onFetchFailed(fetch, task.id, s.error.toUiMessage())
            TransferState.Cancelled -> onFetchFailed(fetch, task.id, UiMessage.ConnectionError(ErrorKind.CANCELLED))
        }
    }

    private fun onFetchFailed(fetch: MediaFetch, id: TransferId, error: UiMessage) {
        updateShown(fetch.remotePath) { copy(error = error, progress = null, progressLabel = null) }
        // A photo fetched ahead fails in silence: it is asked for again when the user gets to it.
        if (!isShown(fetch.remotePath)) {
            transfers.dismissTransfer(id)
            fetch.id = null
        }
    }

    /** Ends [fetch] wherever it is. A preview is not a download: nothing of it stays in the queue. */
    private fun cancel(fetch: MediaFetch) {
        fetch.job?.cancel()
        fetch.id?.let { id ->
            transfers.cancelTransfer(id)
            transfers.dismissTransfer(id)
        }
    }

    // -------------------------------------------------------------------------------------- actions

    private fun openExternally() {
        val content = _state.value.content ?: return
        if (content is ViewerContentUi.Media && content.localPath != null) {
            scope.launch { _effects.emit(ViewerEffect.OpenLocalFile(content.localPath, content.fileName, content.mimeType)) }
            return
        }
        scope.launch {
            when (val res = transfers.enqueueOpenFile(HostId(content.hostId), RemotePath.of(content.remotePath))) {
                is DomainResult.Success -> externalOpenId = res.value
                is DomainResult.Failure -> _effects.emit(ViewerEffect.ShowMessage(res.error.toUiMessage()))
            }
        }
    }

    private fun download() {
        val content = _state.value.content ?: return
        scope.launch {
            when (val res = transfers.enqueueDownloads(HostId(content.hostId), listOf(RemotePath.of(content.remotePath)))) {
                is DomainResult.Success -> downloadBatches.followDownloads(res.value, transfers.downloadsDisplayLabel) {
                    _effects.emit(ViewerEffect.ShowMessage(it))
                }
                is DomainResult.Failure -> _effects.emit(ViewerEffect.ShowMessage(res.error.toUiMessage()))
            }
        }
    }

    private fun share() {
        val media = _state.value.content as? ViewerContentUi.Media ?: return
        val path = media.localPath ?: return
        scope.launch { _effects.emit(ViewerEffect.ShareLocalFile(path, media.fileName, media.mimeType)) }
    }

    private fun copyContent(content: ViewerContentUi.Text) {
        if (rawText.length <= MAX_CLIPBOARD_CHARS) return copy(content.fileName, rawText)
        val isEnd = content.window == ViewerWindow.TAIL
        val part = if (isEnd) rawText.takeLast(MAX_CLIPBOARD_CHARS) else rawText.take(MAX_CLIPBOARD_CHARS)
        copy(content.fileName, part, done = UiMessage.CopiedPartly(isEnd))
    }

    private fun copy(label: String, text: String, done: UiMessage = UiMessage.CopiedToClipboard(label)) {
        scope.launch { _effects.emit(ViewerEffect.CopyToClipboard(label, text, done)) }
    }

    private fun close() {
        val editor = (_state.value.content as? ViewerContentUi.Text)?.editor
        if (editor != null && (editor.isSaving || editor.hasChanges)) return leaveEditor()
        resetJobs()
        rawText = ""
        _state.value = ViewerState()
    }

    private fun resetJobs() {
        loadJob?.cancel()
        loadJob = null
        searchJob?.cancel()
        shownFetch?.let(::cancel)
        shownFetch = null
        nextFetch?.let(::cancel)
        nextFetch = null
    }

    private fun updateText(block: ViewerContentUi.Text.() -> ViewerContentUi.Text) {
        _state.update { current ->
            val text = current.content as? ViewerContentUi.Text ?: return@update current
            current.copy(content = text.block())
        }
    }

    private fun updateMedia(block: ViewerContentUi.Media.() -> ViewerContentUi.Media) {
        _state.update { current ->
            val media = current.content as? ViewerContentUi.Media ?: return@update current
            current.copy(content = media.block())
        }
    }

    private fun isShown(remotePath: String) = _state.value.content?.remotePath == remotePath

    /** Changes the file on screen only while it is [remotePath]: a photo fetched ahead has nothing to show yet. */
    private fun updateShown(remotePath: String, block: ViewerContentUi.Media.() -> ViewerContentUi.Media) =
        updateMedia { if (this.remotePath == remotePath) block() else this }

    companion object {
        private const val MAX_LINE_CHARS = 2_000

        /** 400 KB on their way to the clipboard; the binder calls of the app share 1 MB. */
        private const val MAX_CLIPBOARD_CHARS = 200_000
        private const val LINES_PER_CHECK = 1_024
        private const val FONT_STEP = 0.1f
        private const val MIN_FONT_SCALE = 0.7f
        private const val MAX_FONT_SCALE = 1.8f
        internal val ansiEscape = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")

        /** Splits text into display lines: tabs expanded, ANSI colors stripped, huge lines chunked. */
        fun splitDisplayLines(text: String): List<TextLineUi> {
            val raw = text.split('\n')
            val logical = if (raw.size > 1 && raw.last().isEmpty()) raw.dropLast(1) else raw
            val out = ArrayList<TextLineUi>(logical.size)
            logical.forEachIndexed { index, original ->
                // The pattern is costly on a phone: a million plain lines do not run it.
                val plain = if ('\u001B' in original) original.replace(ansiEscape, "") else original
                val clean = plain.replace("\t", "    ")
                if (clean.length <= MAX_LINE_CHARS) {
                    out += TextLineUi(index + 1, clean)
                } else {
                    var start = 0
                    while (start < clean.length) {
                        var end = minOf(start + MAX_LINE_CHARS, clean.length)
                        if (end < clean.length && clean[end - 1].isHighSurrogate()) end--
                        out += TextLineUi(if (start == 0) index + 1 else null, clean.substring(start, end))
                        start = end
                    }
                }
            }
            return out
        }

        /**
         * The matches of [query], in the order of the file. Looks down from [fromLine] and then up from
         * it, so that the [ViewerContentUi.Text.MAX_MATCHES] kept are those around the reader.
         */
        fun computeMatches(
            lines: List<TextLineUi>,
            query: String,
            fromLine: Int = 0,
            checkActive: () -> Unit = {},
        ): List<TextMatchUi> {
            if (query.isBlank()) return emptyList()
            val from = fromLine.coerceIn(0, lines.size)
            val matches = ArrayList<TextMatchUi>()
            search@ for (i in lines.indices) {
                if (i % LINES_PER_CHECK == 0) checkActive()
                val index = if (from + i < lines.size) from + i else lines.lastIndex - i
                // The next piece of a split line completes the matches that cross the cut.
                val nextPiece = lines.getOrNull(index + 1)?.takeIf { it.number == null }?.text.orEmpty()
                val text = lines[index].text + nextPiece.take(query.length - 1)
                var found = text.indexOf(query, ignoreCase = true)
                while (found >= 0) {
                    matches += TextMatchUi(index, found, found + query.length)
                    if (matches.size == ViewerContentUi.Text.MAX_MATCHES) break@search
                    found = text.indexOf(query, found + query.length, ignoreCase = true)
                }
            }
            matches.sortWith(compareBy({ it.line }, { it.start }))
            return matches
        }

        internal fun TextLanguage.toSyntax(): SyntaxLanguage = SyntaxLanguage.valueOf(name)
    }
}

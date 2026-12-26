package sh.portus.presentation.viewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.TextLanguage
import sh.portus.domain.model.TextPreview
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferState
import sh.portus.domain.port.inbound.PreviewRemoteFileUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.domain.service.MimeTypeResolver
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
 *   image or PDF pages rendered by the UI).
 */
class ViewerStore(
    private val preview: PreviewRemoteFileUseCase,
    private val transfers: TransferRemoteFileUseCase,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(ViewerState())
    val state: StateFlow<ViewerState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<ViewerEffect>(extraBufferCapacity = 16)

    /** A download is told when it is saved; a big one also while it runs. */
    private val downloadBatches = TransferBatches(transfers.tasks, scope)
    val effects: SharedFlow<ViewerEffect> = _effects.asSharedFlow()

    private var loadJob: Job? = null
    private var mediaWatchJob: Job? = null
    private var mediaTransferId: TransferId? = null
    private var externalOpenId: TransferId? = null
    private var rawText: String = ""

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
            is ViewerIntent.OpenImage -> openMedia(intent.hostId, intent.remotePath, intent.fileName, intent.sizeBytes, MediaKind.IMAGE)
            is ViewerIntent.OpenPdf -> openMedia(intent.hostId, intent.remotePath, intent.fileName, intent.sizeBytes, MediaKind.PDF)
            ViewerIntent.Close -> close()

            ViewerIntent.ToggleWrap -> updateText { copy(wrapLines = !wrapLines) }
            ViewerIntent.ToggleLineNumbers -> updateText { copy(showLineNumbers = !showLineNumbers) }
            ViewerIntent.ZoomIn -> updateText { copy(fontScale = (fontScale + FONT_STEP).coerceAtMost(MAX_FONT_SCALE)) }
            ViewerIntent.ZoomOut -> updateText { copy(fontScale = (fontScale - FONT_STEP).coerceAtLeast(MIN_FONT_SCALE)) }
            ViewerIntent.ToggleSearch -> updateText {
                if (searchOpen) copy(searchOpen = false, searchQuery = "", matches = emptyList(), currentMatch = -1)
                else copy(searchOpen = true)
            }
            is ViewerIntent.UpdateSearch -> search(intent.query)
            ViewerIntent.NextMatch -> stepMatch(+1)
            ViewerIntent.PreviousMatch -> stepMatch(-1)
            is ViewerIntent.SwitchWindow -> (_state.value.content as? ViewerContentUi.Text)?.let { loadText(it, intent.window) }
            ViewerIntent.Reload -> when (val content = _state.value.content) {
                is ViewerContentUi.Text -> loadText(content, content.window)
                is ViewerContentUi.Media -> openMedia(content.hostId, content.remotePath, content.fileName, -1L, content.kind)
                null -> Unit
            }

            ViewerIntent.OpenExternally -> openExternally()
            ViewerIntent.Download -> download()
            ViewerIntent.Share -> share()
            ViewerIntent.CopyPath -> _state.value.content?.let { content ->
                copy("Ruta", content.remotePath, done = UiMessage.PathCopied)
            }
            ViewerIntent.CopyContent -> (_state.value.content as? ViewerContentUi.Text)?.let { content ->
                if (!content.isBinary && rawText.isNotEmpty()) copy(content.fileName, rawText)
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
        updateText { copy(isLoading = true, error = null, window = window) }
        loadJob = scope.launch {
            val domainWindow = if (window == ViewerWindow.TAIL) PreviewWindow.TAIL else PreviewWindow.HEAD
            when (val res = preview.loadText(HostId(content.hostId), RemotePath.of(content.remotePath), domainWindow)) {
                is DomainResult.Failure -> updateText { copy(isLoading = false, error = res.error.toUiMessage()) }
                is DomainResult.Success -> applyPreview(res.value)
            }
        }
    }

    private fun applyPreview(preview: TextPreview) {
        rawText = if (preview.isBinary) "" else preview.text
        val lines = if (preview.isBinary) emptyList() else splitDisplayLines(preview.text)
        val windowLabel = if (preview.isTruncated) {
            val shown = ByteSizeFormatter.format(preview.windowBytes)
            val total = ByteSizeFormatter.format(preview.totalBytes)
            if (preview.window == PreviewWindow.TAIL) "Últimos $shown de $total" else "Primeros $shown de $total"
        } else {
            null
        }
        updateText {
            val updated = copy(
                isLoading = false,
                lines = lines,
                language = preview.language.toSyntax(),
                sizeLabel = ByteSizeFormatter.format(preview.totalBytes),
                windowLabel = windowLabel,
                window = if (preview.window == PreviewWindow.TAIL) ViewerWindow.TAIL else ViewerWindow.HEAD,
                canSwitchWindow = preview.isTruncated,
                isBinary = preview.isBinary,
                charset = preview.charsetName,
                error = null,
            )
            val matches = computeMatches(lines, updated.searchQuery)
            updated.copy(matches = matches, currentMatch = if (matches.isEmpty()) -1 else 0)
        }
        if (preview.window == PreviewWindow.TAIL && !preview.isBinary) {
            scope.launch { _effects.emit(ViewerEffect.ScrollToLine((lines.size - 1).coerceAtLeast(0))) }
        }
    }

    private fun search(query: String) {
        val text = _state.value.content as? ViewerContentUi.Text ?: return
        val matches = computeMatches(text.lines, query)
        val current = if (matches.isEmpty()) -1 else 0
        updateText { copy(searchOpen = true, searchQuery = query, matches = matches, currentMatch = current) }
        if (current >= 0) scope.launch { _effects.emit(ViewerEffect.ScrollToLine(matches[current].line)) }
    }

    private fun stepMatch(delta: Int) {
        val text = _state.value.content as? ViewerContentUi.Text ?: return
        if (text.matches.isEmpty()) return
        val next = ((text.currentMatch + delta) % text.matches.size + text.matches.size) % text.matches.size
        updateText { copy(currentMatch = next) }
        scope.launch { _effects.emit(ViewerEffect.ScrollToLine(text.matches[next].line)) }
    }

    // ------------------------------------------------------------------------------- image and pdf

    private fun openMedia(hostId: String, remotePath: String, fileName: String, sizeBytes: Long, kind: MediaKind) {
        resetJobs()
        _state.value = ViewerState(
            ViewerContentUi.Media(
                hostId = hostId,
                remotePath = remotePath,
                fileName = fileName,
                kind = kind,
                sizeLabel = if (sizeBytes >= 0L) ByteSizeFormatter.format(sizeBytes) else "",
                mimeType = MimeTypeResolver.resolve(fileName),
                progress = 0f,
                progressLabel = "Conectando…",
            ),
        )
        scope.launch {
            when (val res = transfers.enqueueOpenFile(HostId(hostId), RemotePath.of(remotePath), sizeBytes)) {
                is DomainResult.Failure -> updateMedia { copy(error = res.error.toUiMessage(), progress = null, progressLabel = null) }
                is DomainResult.Success -> watchMedia(res.value)
            }
        }
    }

    private fun watchMedia(id: TransferId) {
        mediaTransferId = id
        mediaWatchJob?.cancel()
        mediaWatchJob = scope.launch {
            transfers.tasks.collect { tasks ->
                val task = tasks.firstOrNull { it.id == id } ?: return@collect
                when (val s = task.state) {
                    // Previews are single files: only folder archives prepare.
                    TransferState.Queued, is TransferState.Preparing -> updateMedia { copy(progressLabel = "En cola…") }
                    is TransferState.Running -> updateMedia {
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
                    is TransferState.Retrying -> updateMedia { copy(progressLabel = "Reconectando…") }
                    is TransferState.Paused -> updateMedia { copy(progressLabel = "En pausa") }
                    is TransferState.Completed -> {
                        val local = s.localFile
                        if (local != null) {
                            updateMedia {
                                copy(
                                    localPath = local.absolutePath,
                                    mimeType = local.mimeType,
                                    sizeLabel = ByteSizeFormatter.format(local.sizeBytes),
                                    progress = 1f,
                                    progressLabel = null,
                                )
                            }
                            transfers.notifyLocalFileOpened(local.absolutePath)
                            // Shown in-app: keep the transfer queue free of preview clutter.
                            transfers.dismissTransfer(id)
                            mediaTransferId = null
                        }
                        mediaWatchJob?.cancel()
                    }
                    is TransferState.Failed -> {
                        updateMedia { copy(error = s.error.toUiMessage(), progress = null, progressLabel = null) }
                        mediaWatchJob?.cancel()
                    }
                    TransferState.Cancelled -> {
                        updateMedia { copy(error = UiMessage.ConnectionError(sh.portus.presentation.common.ErrorKind.CANCELLED), progress = null, progressLabel = null) }
                        mediaWatchJob?.cancel()
                    }
                }
            }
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

    private fun copy(label: String, text: String, done: UiMessage = UiMessage.CopiedToClipboard(label)) {
        scope.launch {
            _effects.emit(ViewerEffect.CopyToClipboard(label, text))
            _effects.emit(ViewerEffect.ShowMessage(done))
        }
    }

    private fun close() {
        mediaTransferId?.let { id ->
            val unfinished = transfers.tasks.value.firstOrNull { it.id == id }?.isUnfinished == true
            if (unfinished) transfers.cancelTransfer(id)
        }
        resetJobs()
        rawText = ""
        _state.value = ViewerState()
    }

    private fun resetJobs() {
        loadJob?.cancel()
        loadJob = null
        mediaWatchJob?.cancel()
        mediaWatchJob = null
        mediaTransferId?.let { id ->
            val unfinished = transfers.tasks.value.firstOrNull { it.id == id }?.isUnfinished == true
            if (unfinished) transfers.cancelTransfer(id)
        }
        mediaTransferId = null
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

    companion object {
        private const val MAX_LINE_CHARS = 2_000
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
                val clean = original.replace(ansiEscape, "").replace("\t", "    ")
                if (clean.length <= MAX_LINE_CHARS) {
                    out += TextLineUi(index + 1, clean)
                } else {
                    clean.chunked(MAX_LINE_CHARS).forEachIndexed { chunk, part ->
                        out += TextLineUi(if (chunk == 0) index + 1 else null, part)
                    }
                }
            }
            return out
        }

        fun computeMatches(lines: List<TextLineUi>, query: String): List<TextMatchUi> {
            if (query.isBlank()) return emptyList()
            val matches = ArrayList<TextMatchUi>()
            for ((index, line) in lines.withIndex()) {
                var from = 0
                while (true) {
                    val found = line.text.indexOf(query, from, ignoreCase = true)
                    if (found < 0) break
                    matches += TextMatchUi(index, found, found + query.length)
                    if (matches.size >= ViewerContentUi.Text.MAX_MATCHES) return matches
                    from = found + query.length.coerceAtLeast(1)
                }
            }
            return matches
        }

        internal fun TextLanguage.toSyntax(): SyntaxLanguage = SyntaxLanguage.valueOf(name)
    }
}

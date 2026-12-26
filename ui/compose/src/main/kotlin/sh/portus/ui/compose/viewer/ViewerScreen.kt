package sh.portus.ui.compose.viewer

import sh.portus.designsystem.compose.components.PortusMenuDivider
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.components.PortusMenu
import sh.portus.designsystem.compose.components.PortusFileName
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import sh.portus.designsystem.compose.components.PortusSpinner
import sh.portus.designsystem.compose.components.PortusTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import sh.portus.designsystem.compose.components.PortusCircleButton
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusIconButton
import sh.portus.designsystem.compose.components.PortusMiniPill
import sh.portus.designsystem.compose.components.PortusMotion
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusProgressBar
import sh.portus.designsystem.compose.components.PortusSegmentedBar
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusColors
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.viewer.MediaKind
import sh.portus.presentation.viewer.SyntaxHighlighter
import sh.portus.presentation.viewer.SyntaxLanguage
import sh.portus.presentation.viewer.TextLineUi
import sh.portus.presentation.viewer.TextMatchUi
import sh.portus.presentation.viewer.TokenKind
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerEffect
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerWindow
import sh.portus.ui.compose.common.LocalImageState
import sh.portus.ui.compose.common.rememberThumbnail
import sh.portus.ui.compose.common.rememberViewerImage
import sh.portus.ui.compose.common.toSpanishText
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import sh.portus.designsystem.compose.components.isLargeText

@Composable
fun ViewerScreen(
    content: ViewerContentUi,
    onIntent: (ViewerIntent) -> Unit,
    scrollRequests: Flow<ViewerEffect.ScrollToLine>,
    modifier: Modifier = Modifier,
) {
    // Kept while editing: the editor opens at the first line on screen, and leaving it comes back there.
    val listState = rememberLazyListState()
    val editor = (content as? ViewerContentUi.Text)?.editor
    if (content is ViewerContentUi.Text && editor != null) {
        TextEditor(content, editor, onIntent, modifier)
        return
    }

    val searching = content is ViewerContentUi.Text && content.searchOpen
    BackHandler { onIntent(if (searching) ViewerIntent.ToggleSearch else ViewerIntent.Close) }

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        ViewerTopBar(content = content, onIntent = onIntent, onEdit = { onIntent(ViewerIntent.Edit(listState.firstVisibleItemIndex)) })
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
        when (content) {
            is ViewerContentUi.Text -> TextViewerBody(content, onIntent, scrollRequests, listState)
            is ViewerContentUi.Media -> MediaViewerBody(content, onIntent)
        }
    }
}

/** The head of the viewer and of its editor: the way back, whose text it is, and what can be done with it. */
@Composable
internal fun ViewerHeader(
    fileName: String,
    detail: String,
    backLabel: String,
    onBack: () -> Unit,
    detailColor: Color = PortusThemeTokens.colors.textMuted,
    actions: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        PortusCircleButton(icon = PortusIcons.ArrowLeft, contentDescription = backLabel, onClick = onBack)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
            PortusFileName(
                fullName = fileName,
                isDirectory = false,
                style = TextStyle(fontFamily = InstrumentSansFamily, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
            Text(
                text = detail,
                style = PortusThemeTokens.mono.meta,
                color = detailColor,
                maxLines = if (isLargeText) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        actions()
    }
}

@Composable
private fun ViewerTopBar(
    content: ViewerContentUi,
    onIntent: (ViewerIntent) -> Unit,
    onEdit: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    var menuOpen by remember { mutableStateOf(false) }
    val subtitle = when (content) {
        is ViewerContentUi.Text -> listOfNotNull(
            content.sizeLabel.takeIf { it.isNotBlank() },
            content.charset.takeIf { !content.isLoading && !content.isBinary },
            "${content.lines.size} líneas".takeIf { !content.isLoading && !content.isBinary },
        ).joinToString(" · ")
        is ViewerContentUi.Media -> listOfNotNull(
            "${content.photoIndex + 1}/${content.photos.size}".takeIf { content.photos.size > 1 },
            content.sizeLabel.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
    }

    ViewerHeader(
        fileName = content.fileName,
        detail = if (subtitle.isBlank()) content.remotePath else "$subtitle · ${content.remotePath}",
        backLabel = "Cerrar visor",
        onBack = { onIntent(ViewerIntent.Close) },
    ) {
        if (content is ViewerContentUi.Text && content.canEdit && !content.isLoading) {
            PortusCircleButton(
                icon = PortusIcons.Edit,
                contentDescription = "Editar",
                enabled = !content.isOpeningEditor,
                onClick = onEdit,
            )
        }
        if (content is ViewerContentUi.Text && !content.isBinary) {
            PortusCircleButton(
                icon = PortusIcons.Search,
                contentDescription = "Buscar en el archivo",
                containerColor = if (content.searchOpen) colors.accent else colors.surface,
                contentColor = if (content.searchOpen) colors.onAccent else colors.textPrimary,
                onClick = { onIntent(ViewerIntent.ToggleSearch) },
            )
        }
        if (content is ViewerContentUi.Media && content.isReady) {
            PortusCircleButton(
                icon = PortusIcons.Share,
                contentDescription = "Compartir",
                onClick = { onIntent(ViewerIntent.Share) },
            )
        }
        Box {
            PortusCircleButton(
                icon = PortusIcons.MoreHorizontal,
                contentDescription = "Más acciones",
                onClick = { menuOpen = true },
            )
            PortusMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                if (content is ViewerContentUi.Text && !content.isBinary) {
                    MenuEntry("Ajustar líneas", PortusIcons.WrapText, selected = content.wrapLines) {
                        menuOpen = false
                        onIntent(ViewerIntent.ToggleWrap)
                    }
                    if (content.canShowLineNumbers) {
                        MenuEntry("Números de línea", PortusIcons.Hash, selected = content.showLineNumbers) {
                            menuOpen = false
                            onIntent(ViewerIntent.ToggleLineNumbers)
                        }
                    }
                    MenuEntry("Aumentar texto", PortusIcons.ZoomIn) { onIntent(ViewerIntent.ZoomIn) }
                    MenuEntry("Reducir texto", PortusIcons.ZoomOut) { onIntent(ViewerIntent.ZoomOut) }
                    if (content.canSwitchWindow) {
                        if (content.window == ViewerWindow.TAIL) {
                            MenuEntry("Ver el inicio del archivo", PortusIcons.ArrowToTop) {
                                menuOpen = false
                                onIntent(ViewerIntent.SwitchWindow(ViewerWindow.HEAD))
                            }
                        } else {
                            MenuEntry("Ver el final del archivo", PortusIcons.ArrowToBottom) {
                                menuOpen = false
                                onIntent(ViewerIntent.SwitchWindow(ViewerWindow.TAIL))
                            }
                        }
                    }
                    MenuEntry("Copiar contenido", PortusIcons.Clipboard) { menuOpen = false; onIntent(ViewerIntent.CopyContent) }
                    MenuEntry("Recargar", PortusIcons.Refresh) { menuOpen = false; onIntent(ViewerIntent.Reload) }
                }
                MenuEntry("Copiar ruta", PortusIcons.Copy) { menuOpen = false; onIntent(ViewerIntent.CopyPath) }
                MenuEntry("Abrir con otra app", PortusIcons.ExternalLink) { menuOpen = false; onIntent(ViewerIntent.OpenExternally) }
                MenuEntry("Descargar", PortusIcons.Download) { menuOpen = false; onIntent(ViewerIntent.Download) }
            }
        }
    }
}

@Composable
private fun MenuEntry(label: String, icon: ImageVector, selected: Boolean = false, onClick: () -> Unit) {
    PortusMenuItem(label = label, icon = icon, selected = selected, onClick = onClick)
}

@Composable
private fun TextViewerBody(
    content: ViewerContentUi.Text,
    onIntent: (ViewerIntent) -> Unit,
    scrollRequests: Flow<ViewerEffect.ScrollToLine>,
    listState: LazyListState,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono

    // Kept until the lines are there to be measured: it arrives with the text that is still loading.
    var scrollTarget by remember { mutableStateOf<ViewerEffect.ScrollToLine?>(null) }

    LaunchedEffect(scrollRequests) {
        scrollRequests.collect { scrollTarget = it }
    }

    if (content.searchOpen) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            PortusTextField(
                value = content.searchQuery,
                onValueChange = { onIntent(ViewerIntent.UpdateSearch(it, fromLine = listState.firstVisibleItemIndex)) },
                label = null,
                placeholder = "Buscar en el archivo…",
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                onKeyboardAction = { onIntent(ViewerIntent.NextMatch) },
                modifier = Modifier.weight(1f),
            )
            Text(
                text = content.matchLabel,
                style = mono.meta,
                color = if (content.matches.isEmpty()) colors.danger else colors.textMuted,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            PortusIconButton(PortusIcons.ChevronUp, "Anterior", { onIntent(ViewerIntent.PreviousMatch) }, size = 38.dp)
            PortusIconButton(PortusIcons.ChevronDown, "Siguiente", { onIntent(ViewerIntent.NextMatch) }, size = 38.dp)
        }
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
    }

    content.windowLabel?.let { label ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surface)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = "$label · vista parcial sin descargar",
                style = mono.meta,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            PortusMiniPill(
                label = if (content.window == ViewerWindow.TAIL) "Ver inicio" else "Ver final",
                active = true,
                onClick = {
                    onIntent(
                        ViewerIntent.SwitchWindow(
                            if (content.window == ViewerWindow.TAIL) ViewerWindow.HEAD else ViewerWindow.TAIL,
                        ),
                    )
                },
            )
        }
    }

    when {
        content.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PortusSpinner()
        }
        content.error != null -> CenteredMessage(
            title = "No se pudo abrir el archivo",
            detail = content.error!!.toSpanishText(),
            primaryLabel = "Reintentar",
            onPrimary = { onIntent(ViewerIntent.Reload) },
            secondaryLabel = "Abrir con otra app",
            onSecondary = { onIntent(ViewerIntent.OpenExternally) },
        )
        content.isBinary -> CenteredMessage(
            title = "Archivo binario",
            detail = "No parece texto. Puedes abrirlo con otra app o descargarlo.",
            primaryLabel = "Abrir con otra app",
            onPrimary = { onIntent(ViewerIntent.OpenExternally) },
            secondaryLabel = "Descargar",
            onSecondary = { onIntent(ViewerIntent.Download) },
        )
        content.lines.isEmpty() || (content.lines.size == 1 && content.lines.first().text.isEmpty()) ->
            CenteredMessage(
                title = "Archivo vacío",
                detail = content.remotePath,
                primaryLabel = "Editar".takeIf { content.canEdit },
                onPrimary = { onIntent(ViewerIntent.Edit(fromLine = 0)) },
            )
        else -> TextLines(content, listState, scrollTarget, onScrolled = { scrollTarget = null })
    }
}

/** Room at both sides of a line; the numbers take the start one when shown. */
internal val UNNUMBERED_START = 12.dp
internal val LINE_END = 10.dp

@Composable
private fun TextLines(
    content: ViewerContentUi.Text,
    listState: LazyListState,
    scrollTarget: ViewerEffect.ScrollToLine?,
    onScrolled: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val textStyle = mono.viewer.copy(
        fontSize = (12f * content.fontScale).sp,
        lineHeight = (17f * content.fontScale).sp,
        color = colors.textPrimary,
    )
    val gutterStyle = textStyle.copy(color = colors.textDim)
    val maxNumberDigits = (content.lines.lastOrNull { it.number != null }?.number ?: 1).toString().length
    val measurer = rememberTextMeasurer()
    val charWidthPx = remember(textStyle) { measurer.measure("0", textStyle).size.width.coerceAtLeast(1) }
    val density = LocalDensity.current
    val gutterWidth = with(density) { (charWidthPx * (maxNumberDigits + 1)).toDp() } + 8.dp

    val matchesByLine = remember(content.matches, content.currentMatch) {
        content.matches.withIndex().flatMap { (index, match) ->
            val isCurrent = index == content.currentMatch
            // What passes the end of a split line is painted at the start of its next piece.
            val rest = match.end - content.lines[match.line].text.length
            listOfNotNull(match to isCurrent, if (rest > 0) TextMatchUi(match.line + 1, 0, rest) to isCurrent else null)
        }.groupBy { (match, _) -> match.line }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportWidth = maxWidth
        val contentWidth = if (content.wrapLines) {
            viewportWidth
        } else {
            val longest = remember(content.lines) { content.lines.maxOfOrNull { it.text.length } ?: 0 }
            val textWidth = with(density) { (charWidthPx * (longest + 2)).toDp() }
            maxOf(viewportWidth, textWidth + (if (content.showsLineNumbers) gutterWidth else 0.dp) + 20.dp)
        }
        val horizontal = rememberScrollState()
        LaunchedEffect(scrollTarget) {
            val target = scrollTarget ?: return@LaunchedEffect
            val line = content.lines.getOrNull(target.line)
            if (line != null) with(density) {
                val textStart = if (content.showsLineNumbers) gutterWidth.roundToPx() else UNNUMBERED_START.roundToPx()
                val textWidth = constraints.maxWidth - textStart - LINE_END.roundToPx()
                val at = measurer.measure(
                    text = line.text,
                    style = textStyle,
                    softWrap = content.wrapLines,
                    constraints = if (content.wrapLines) Constraints(maxWidth = textWidth) else Constraints(),
                ).getCursorRect(target.column.coerceAtMost(line.text.length))
                // Three rows of context above, whatever the lines before it measure.
                listState.scrollToItem(target.line, (at.top - 3 * textStyle.lineHeight.toPx()).roundToInt())
                if (!content.wrapLines) {
                    val left = textStart + at.left.roundToInt()
                    val right = left + charWidthPx * content.searchQuery.length
                    val shown = horizontal.value..horizontal.value + constraints.maxWidth
                    if (left !in shown || right !in shown) horizontal.scrollTo(left - constraints.maxWidth / 3)
                }
            }
            onScrolled()
        }
        SelectionContainer(
            modifier = Modifier
                .fillMaxSize()
                .then(if (content.wrapLines) Modifier else Modifier.horizontalScroll(horizontal)),
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp),
                modifier = Modifier.width(contentWidth).fillMaxSize(),
            ) {
                itemsIndexed(content.lines) { index, line ->
                    TextLineRow(
                        line = line,
                        language = content.language,
                        matches = matchesByLine[index].orEmpty(),
                        showNumbers = content.showsLineNumbers,
                        gutterWidth = gutterWidth,
                        textStyle = textStyle,
                        gutterStyle = gutterStyle,
                        wrap = content.wrapLines,
                        colors = colors,
                    )
                }
            }
        }
    }
}

@Composable
private fun TextLineRow(
    line: TextLineUi,
    language: SyntaxLanguage,
    matches: List<Pair<TextMatchUi, Boolean>>,
    showNumbers: Boolean,
    gutterWidth: androidx.compose.ui.unit.Dp,
    textStyle: TextStyle,
    gutterStyle: TextStyle,
    wrap: Boolean,
    colors: PortusColors,
) {
    val tokens = remember(line.text, language) {
        runCatching { SyntaxHighlighter.highlight(line.text, language) }.getOrDefault(emptyList())
    }
    val annotated = remember(line.text, tokens, matches, colors) {
        buildHighlighted(line.text, tokens, matches, colors)
    }
    Row(modifier = Modifier.padding(end = LINE_END)) {
        if (showNumbers) {
            // Selecting text to copy it leaves the numbers out.
            DisableSelection {
                Text(
                    text = line.number?.toString() ?: "",
                    style = gutterStyle,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier
                        .width(gutterWidth)
                        .padding(end = 8.dp),
                )
            }
        } else {
            Spacer(Modifier.width(UNNUMBERED_START))
        }
        Text(
            text = annotated,
            style = textStyle,
            softWrap = wrap,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

private fun buildHighlighted(
    text: String,
    tokens: List<sh.portus.presentation.viewer.TokenSpan>,
    matches: List<Pair<TextMatchUi, Boolean>>,
    colors: PortusColors,
): AnnotatedString = buildAnnotatedString {
    append(text)
    for (token in tokens) {
        val style = when (token.kind) {
            TokenKind.COMMENT -> SpanStyle(color = colors.syntaxComment)
            TokenKind.STRING -> SpanStyle(color = colors.syntaxString)
            TokenKind.NUMBER -> SpanStyle(color = colors.syntaxNumber)
            TokenKind.KEY -> SpanStyle(color = colors.syntaxKey)
            TokenKind.KEYWORD -> SpanStyle(color = colors.syntaxKeyword, fontWeight = FontWeight.Medium)
            TokenKind.LITERAL -> SpanStyle(color = colors.syntaxLiteral)
            TokenKind.VARIABLE -> SpanStyle(color = colors.syntaxVariable)
            TokenKind.SECTION -> SpanStyle(color = colors.syntaxSection, fontWeight = FontWeight.SemiBold)
            TokenKind.TIMESTAMP -> SpanStyle(color = colors.textDim)
            TokenKind.LOG_ERROR -> SpanStyle(color = colors.danger, fontWeight = FontWeight.SemiBold)
            TokenKind.LOG_WARN -> SpanStyle(color = colors.warn, fontWeight = FontWeight.SemiBold)
            TokenKind.LOG_INFO -> SpanStyle(color = colors.info)
            TokenKind.LOG_DEBUG -> SpanStyle(color = colors.textDim)
        }
        addStyle(style, token.start.coerceIn(0, text.length), token.end.coerceIn(0, text.length))
    }
    for ((match, isCurrent) in matches) {
        val start = match.start.coerceIn(0, text.length)
        val end = match.end.coerceIn(start, text.length)
        addStyle(
            SpanStyle(
                background = if (isCurrent) colors.searchHighlightActive else colors.searchHighlight,
                color = if (isCurrent) colors.onAccent else Color.Unspecified,
            ),
            start,
            end,
        )
    }
}

@Composable
private fun MediaViewerBody(
    content: ViewerContentUi.Media,
    onIntent: (ViewerIntent) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (content.kind == MediaKind.PDF) PortusThemeTokens.colors.canvas else Color.Black),
    ) {
        if (content.photos.size > 1) PhotoPager(content, onIntent) else MediaPage(content, onIntent)
    }
}

/** The images of the folder, one swipe apart. A zoomed one keeps the finger for itself. */
@Composable
private fun PhotoPager(
    content: ViewerContentUi.Media,
    onIntent: (ViewerIntent) -> Unit,
) {
    val pager = rememberPagerState(initialPage = content.photoIndex) { content.photos.size }
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.settledPage) { onIntent(ViewerIntent.ShowPhoto(pager.settledPage)) }

    HorizontalPager(
        state = pager,
        userScrollEnabled = !zoomed,
        key = { content.photos[it].remotePath },
        modifier = Modifier.fillMaxSize(),
    ) { index ->
        val photo = content.photos[index]
        // The neighbour that shows while the finger drags has only what is already on the phone.
        val page = if (index == content.photoIndex) {
            content
        } else {
            content.copy(localPath = photo.localPath, progress = null, progressLabel = null, error = null)
        }
        MediaPage(page, onIntent, thumbnailPath = photo.thumbnailPath, onZoomed = { zoomed = it })
    }
}

@Composable
private fun MediaPage(
    content: ViewerContentUi.Media,
    onIntent: (ViewerIntent) -> Unit,
    thumbnailPath: String? = null,
    onZoomed: (Boolean) -> Unit = {},
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val dot = PortusThemeTokens.dot
    val localPath = content.localPath
    val isPdf = content.kind == MediaKind.PDF
    val thumbnail by rememberThumbnail(thumbnailPath)

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            content.error != null -> CenteredMessage(
                title = if (isPdf) "No se pudo cargar el PDF" else "No se pudo cargar la imagen",
                detail = content.error!!.toSpanishText(),
                primaryLabel = "Reintentar",
                onPrimary = { onIntent(ViewerIntent.Reload) },
                secondaryLabel = "Abrir con otra app",
                onSecondary = { onIntent(ViewerIntent.OpenExternally) },
            )
            localPath == null && thumbnail != null -> {
                PhotoThumbnail(thumbnail!!)
                PortusProgressBar(
                    progress = content.progress?.takeIf { it > 0f },
                    color = colors.accent,
                    trackColor = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
            localPath == null -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(32.dp),
            ) {
                val progress = content.progress
                if (progress != null && progress > 0f) {
                    Text(
                        text = "${(progress * 100).toInt()}%",
                        style = dot.sectionTitle,
                        color = colors.accent,
                    )
                    Spacer(Modifier.height(14.dp))
                    PortusSegmentedBar(
                        progress = progress,
                        activeColor = colors.accent,
                        height = 14.dp,
                        modifier = Modifier.width(240.dp),
                    )
                } else {
                    PortusSpinner()
                }
                content.progressLabel?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, style = mono.meta, color = colors.textMuted)
                }
            }
            isPdf -> PdfDocumentView(path = localPath, onOpenExternally = { onIntent(ViewerIntent.OpenExternally) })
            else -> ZoomableLocalImage(path = localPath, thumbnail = thumbnail, onZoomed = onZoomed)
        }
    }
}

/** The photo as the listing had it, where the whole one is about to appear. */
@Composable
private fun PhotoThumbnail(bitmap: ImageBitmap) {
    Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
}

@Composable
private fun ZoomableLocalImage(path: String, thumbnail: ImageBitmap?, onZoomed: (Boolean) -> Unit) {
    val colors = PortusThemeTokens.colors
    val image by rememberViewerImage(path)

    when (val state = image) {
        LocalImageState.Loading -> if (thumbnail != null) PhotoThumbnail(thumbnail) else PortusSpinner()
        LocalImageState.Failed -> CenteredMessage(
            title = "Formato no compatible",
            detail = "Android no puede mostrar esta imagen. Prueba «Abrir con otra app».",
        )
        is LocalImageState.Ready -> ZoomableImage(state.bitmap, onZoomed)
    }
}

/**
 * Pinch and double tap zoom where the fingers are; one finger moves the zoomed image, and at its
 * own size leaves the swipe to the photos around it.
 */
@Composable
private fun ZoomableImage(bitmap: ImageBitmap, onZoomed: (Boolean) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(Size(1f, 1f)) }
    val scope = rememberCoroutineScope()
    var doubleTapZoom by remember { mutableStateOf<Job?>(null) }

    val fit = min(viewport.width / bitmap.width, viewport.height / bitmap.height)
    val fitted = Size(bitmap.width * fit, bitmap.height * fit)
    val actualPixels = 1f / fit
    // A long screenshot grows until it fills the width, if it has the detail for it.
    val fill = max(viewport.width / fitted.width, viewport.height / fitted.height)
    val readingScale = max(2.5f, min(fill, actualPixels))
    val maxScale = max(8f, actualPixels * 2f)

    /** Zooms keeping the point at [focus] under the finger, which has moved by [pan]. */
    fun zoomTo(target: Float, focus: Offset, pan: Offset = Offset.Zero) {
        val newScale = target.coerceIn(1f, maxScale)
        val fromCenter = focus - viewport.center
        val moved = (offset - fromCenter) * (newScale / scale) + fromCenter + pan
        val maxX = max(0f, (fitted.width * newScale - viewport.width) / 2f)
        val maxY = max(0f, (fitted.height * newScale - viewport.height) / 2f)
        scale = newScale
        onZoomed(newScale > 1f)
        offset = Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
    }

    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewport = it.toSize() }
            .pointerInput(bitmap, viewport) {
                detectTapGestures(
                    onDoubleTap = { finger ->
                        doubleTapZoom?.cancel()
                        doubleTapZoom = scope.launch {
                            animate(scale, if (scale > 1f) 1f else readingScale, animationSpec = PortusMotion.arrive()) { value, _ ->
                                zoomTo(value, finger)
                            }
                        }
                    },
                )
            }
            .pointerInput(bitmap, viewport) {
                detectZoomAndDrag(ownsDrag = { scale > 1f }) { centroid, pan, zoom ->
                    doubleTapZoom?.cancel()
                    zoomTo(scale * zoom, centroid, pan)
                }
            }
            .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y,
            ),
    )
}

/** `detectTransformGestures` for something inside a pager: a single finger is only taken while [ownsDrag]. */
private suspend fun PointerInputScope.detectZoomAndDrag(
    ownsDrag: () -> Boolean,
    onGesture: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
) = awaitEachGesture {
    var zoomSoFar = 1f
    var panSoFar = Offset.Zero
    var pastSlop = false
    awaitFirstDown(requireUnconsumed = false)
    do {
        val event = awaitPointerEvent()
        val taken = event.changes.any { it.isConsumed }
        if (!taken && (ownsDrag() || event.changes.count { it.pressed } > 1)) {
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            zoomSoFar *= zoom
            panSoFar += pan
            val pinched = abs(1f - zoomSoFar) * event.calculateCentroidSize(useCurrent = false)
            pastSlop = pastSlop || pinched > viewConfiguration.touchSlop || panSoFar.getDistance() > viewConfiguration.touchSlop
            if (pastSlop) {
                if (zoom != 1f || pan != Offset.Zero) onGesture(event.calculateCentroid(useCurrent = false), pan, zoom)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
    } while (!taken && event.changes.any { it.pressed })
}

/** What takes the place of a file that can't be shown, announced as it appears. */
@Composable
internal fun CenteredMessage(
    title: String,
    detail: String,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val colors = PortusThemeTokens.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(
                text = title,
                fontFamily = InstrumentSansFamily,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = detail,
                fontFamily = InstrumentSansFamily,
                fontSize = 13.5.sp,
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (primaryLabel != null && onPrimary != null) {
            Spacer(Modifier.height(20.dp))
            PortusPillButton(
                label = primaryLabel,
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                onClick = onPrimary,
            )
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(10.dp))
            PortusPillButton(
                label = secondaryLabel,
                containerColor = colors.surfaceElevated,
                contentColor = colors.textPrimary,
                onClick = onSecondary,
            )
        }
    }
}

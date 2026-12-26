package sh.portus.ui.compose.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import sh.portus.designsystem.compose.components.PortusDockAction
import sh.portus.designsystem.compose.components.PortusDockKey
import sh.portus.designsystem.compose.components.PortusMenu
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState

/**
 * The «+» bar, inside the dock's capsule: what can be added to the open folder. «Pegar» keeps its
 * place, off, when there is nothing to paste here; «Más» holds the rarer ways to create something;
 * the «×» sits where the «+» was.
 */
@Composable
internal fun AddBarActions(
    canPaste: Boolean,
    onUploadFiles: () -> Unit,
    onNewFolder: () -> Unit,
    onPaste: () -> Unit,
    onUploadFolder: () -> Unit,
    onNewFile: () -> Unit,
    onClose: () -> Unit,
) {
    var moreOpen by remember { mutableStateOf(false) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        PortusDockAction(icon = PortusIcons.Upload, label = "Subir", onClick = onUploadFiles, modifier = Modifier.weight(1f))
        PortusDockAction(icon = PortusIcons.FolderPlus, label = "Carpeta", onClick = onNewFolder, modifier = Modifier.weight(1f))
        PortusDockAction(icon = PortusIcons.Clipboard, label = "Pegar", onClick = onPaste, enabled = canPaste, modifier = Modifier.weight(1f))
        Box(Modifier.weight(1f)) {
            PortusDockAction(icon = PortusIcons.MoreHorizontal, label = "Más", onClick = { moreOpen = true }, modifier = Modifier.fillMaxWidth())
            PortusMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                PortusMenuItem(label = "Subir carpeta", icon = PortusIcons.FolderOutline, onClick = {
                    moreOpen = false
                    onUploadFolder()
                })
                PortusMenuItem(label = "Archivo vacío", icon = PortusIcons.FileText, onClick = {
                    moreOpen = false
                    onNewFile()
                })
            }
        }
        PortusDockKey(icon = PortusIcons.Close, contentDescription = "Cerrar", onClick = onClose, signal = true)
    }
}

/**
 * The «+» bar for the folder on screen: each key asks the explorer for its step. The pickers leave
 * the bar behind (it is closed on the way out) and get the server and folder to upload into. «Pegar»
 * is on when something was copied, on this server or another, and off while a paste is running.
 */
@Composable
internal fun BrowserAddBar(
    state: BrowserState,
    onIntent: (BrowserIntent) -> Unit,
    onPickFiles: (hostId: String, folder: String) -> Unit,
    onPickFolder: (hostId: String, folder: String) -> Unit,
) {
    fun pickWith(picker: (String, String) -> Unit) {
        onIntent(BrowserIntent.CloseAddBar)
        state.activeHostId?.let { host -> picker(host, state.currentPath) }
    }
    AddBarActions(
        canPaste = state.canPasteHere && !state.isMutating,
        onUploadFiles = { pickWith(onPickFiles) },
        onNewFolder = { onIntent(BrowserIntent.OpenCreateFolder) },
        onPaste = { onIntent(BrowserIntent.OpenPasteSheet) },
        onUploadFolder = { pickWith(onPickFolder) },
        onNewFile = { onIntent(BrowserIntent.OpenCreateFile) },
        onClose = { onIntent(BrowserIntent.CloseAddBar) },
    )
}

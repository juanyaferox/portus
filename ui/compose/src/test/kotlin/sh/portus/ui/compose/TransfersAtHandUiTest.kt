package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusSheetBody
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.transfers.CancelAllConfirmUi
import sh.portus.presentation.transfers.TransferDirectionUi
import sh.portus.presentation.transfers.TransferItemUi
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.transfers.CancelAllTransfersDialog
import sh.portus.ui.compose.transfers.OperationStrip
import sh.portus.ui.compose.transfers.TransfersSheetContent

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class TransfersAtHandUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun sampleState(active: Boolean = true): TransfersState {
        fun t(
            id: String,
            name: String,
            direction: TransferDirectionUi,
            status: TransferStatusUi,
            detail: String,
            progress: Float?,
        ) = TransferItemUi(
            id = id,
            fileName = name,
            hostName = "nas-casa",
            direction = direction,
            status = status,
            progressFraction = progress,
            detailText = detail,
            canOpen = status == TransferStatusUi.COMPLETED,
            canShare = status == TransferStatusUi.COMPLETED && direction != TransferDirectionUi.UPLOAD,
            canPause = status == TransferStatusUi.RUNNING || status == TransferStatusUi.QUEUED || status == TransferStatusUi.RETRYING,
            canResume = status == TransferStatusUi.PAUSED,
            canRetry = status == TransferStatusUi.FAILED || status == TransferStatusUi.CANCELLED,
            canCancel = status != TransferStatusUi.COMPLETED && status != TransferStatusUi.FAILED && status != TransferStatusUi.CANCELLED,
        )
        val items = buildList {
            if (active) add(t("1", "backup.tar.gz", TransferDirectionUi.DOWNLOAD, TransferStatusUi.RUNNING, "512 MB / 1.2 GB (42%) · 38 MB/s · ~18 s", 0.42f))
            add(t("2", "photo.jpg", TransferDirectionUi.DOWNLOAD, TransferStatusUi.COMPLETED, "8.4 MB · Descargas/Portus", 1f))
            add(t("3", "deploy.sh", TransferDirectionUi.UPLOAD, TransferStatusUi.COMPLETED, "2 KB · nas-casa:/srv", 1f))
            add(t("4", "cut.iso", TransferDirectionUi.DOWNLOAD, TransferStatusUi.CANCELLED, "Cancelado", null))
        }
        return TransfersState(
            items = items,
            activeCount = if (active) 1 else 0,
            pausedCount = 0,
            finishedCount = 3,
            summary = if (active) "Descargando backup.tar.gz · 42% · 38 MB/s" else null,
            summaryProgress = if (active) 0.42f else null,
            heroTitle = if (active) "Descargando de nas-casa" else null,
            speedLabel = if (active) "38 MB/s" else null,
            etaLabel = if (active) "00:18" else null,
            transferredLabel = if (active) "512 MB / 1.2 GB" else null,
            destinationLabel = if (active) "Descargas/Portus" else null,
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun footerButtonsStayVisibleAt320x568() {
        val intents = mutableListOf<TransfersIntent>()
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().background(PortusThemeTokens.colors.canvas), contentAlignment = Alignment.BottomCenter) {
                    PortusSheetBody { TransfersSheetContent(state = sampleState(), onIntent = { intents += it }) }
                }
            }
        }
        compose.onNodeWithText("Pausar").assertIsDisplayed()
        compose.onNodeWithText("Cancelar").assertIsDisplayed().performClick()
        assertEquals(listOf(TransfersIntent.RequestCancelAll), intents)
    }

    @Test
    @Config(qualifiers = "w384dp-h800dp-xhdpi")
    fun footerButtonsStayVisibleAtFontScale15() {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, 1.5f)) {
                PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                    Box(Modifier.fillMaxSize().background(PortusThemeTokens.colors.canvas), contentAlignment = Alignment.BottomCenter) {
                        PortusSheetBody { TransfersSheetContent(state = sampleState(), onIntent = {}) }
                    }
                }
            }
        }
        compose.onNodeWithText("Pausar").assertIsDisplayed()
        compose.onNodeWithText("Cancelar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w384dp-h800dp-xhdpi")
    fun finishedRowsShowDetailAndTriggerOpenShareAndRetry() {
        val intents = mutableListOf<TransfersIntent>()
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().background(PortusThemeTokens.colors.canvas), contentAlignment = Alignment.BottomCenter) {
                    PortusSheetBody { TransfersSheetContent(state = sampleState(active = false), onIntent = { intents += it }) }
                }
            }
        }
        compose.onNodeWithText("8.4 MB · Descargas/Portus").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Compartir").assertIsDisplayed().performClick()
        compose.onNodeWithText("2 KB · nas-casa:/srv").assertIsDisplayed().performClick()
        compose.onNodeWithText("Cancelado").assertIsDisplayed()
        compose.onNodeWithContentDescription("Reintentar").assertIsDisplayed().performClick()

        assertEquals(
            listOf(
                TransfersIntent.OpenFinished("2"),
                TransfersIntent.ShareFinished("2"),
                TransfersIntent.OpenFinished("3"),
                TransfersIntent.Retry("4"),
            ),
            intents,
        )
    }

    @Test
    @Config(qualifiers = "w384dp-h800dp-xhdpi")
    fun operationStripAndCancelAllDialogRenderCleanly() {
        var confirmed = false
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.LIGHT, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().background(PortusThemeTokens.colors.canvas)) {
                    OperationStrip(label = "Borrando 3…")
                    CancelAllTransfersDialog(
                        confirm = CancelAllConfirmUi(count = 2, bytesDoneLabel = "12 MB"),
                        onConfirm = { confirmed = true },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Borrando 3…").assertIsDisplayed()
        compose.onNodeWithText("¿Cancelar 2 transferencias?").assertIsDisplayed()
        compose.onNodeWithText("Cancelar todo").assertIsDisplayed().performClick()
        assertTrue(confirmed)
    }
}

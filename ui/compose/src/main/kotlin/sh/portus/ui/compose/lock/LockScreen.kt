package sh.portus.ui.compose.lock

import sh.portus.designsystem.compose.components.portusBackdrop
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.dotMatrixBackground
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.lock.LockState

/**
 * Full-screen Instrument lock shown over everything while the optional app lock is engaged.
 * Prompts automatically once; the pill button retries after a cancel.
 */
@Composable
fun LockScreen(
    state: LockState,
    onUnlockRequest: () -> Unit,
    onExitApp: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val dot = PortusThemeTokens.dot

    BackHandler(onBack = onExitApp)
    LaunchedEffect(Unit) { onUnlockRequest() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .portusBackdrop()
            // Takes every touch, so nothing behind the lock can be used, without being a button for TalkBack.
            .pointerInput(Unit) {},
    ) {
        Text(
            text = "PORTUS",
            style = dot.wordmark,
            color = colors.textPrimary,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 24.dp),
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(32.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(100.dp)
                    .background(colors.accent.copy(alpha = 0.10f), CircleShape),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(80.dp)
                        .background(colors.surface, CircleShape),
                ) {
                    Icon(
                        imageVector = PortusIcons.Fingerprint,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(
                text = "Bloqueado",
                style = dot.sectionTitle,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            PortusMicroLabel(text = "Portus está bloqueado", color = colors.textDim)
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Usa tu huella, rostro o el PIN del dispositivo para acceder a tus servidores.",
                fontFamily = InstrumentSansFamily,
                fontSize = 14.sp,
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
            state.lastError?.let { error ->
                Spacer(Modifier.height(10.dp))
                Text(
                    error,
                    style = mono.meta,
                    color = colors.danger,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(Modifier.height(26.dp))
            PortusPillButton(
                label = if (state.isAuthenticating) "Verificando…" else "Desbloquear",
                icon = PortusIcons.Fingerprint,
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                enabled = !state.isAuthenticating,
                onClick = onUnlockRequest,
            )
        }
    }
}

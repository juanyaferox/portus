package sh.portus.ui.compose.settings

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import sh.portus.designsystem.compose.components.DockClearance
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusSectionLabel
import sh.portus.designsystem.compose.components.PortusSegmentedSelector
import sh.portus.designsystem.compose.components.PortusSwitch
import sh.portus.designsystem.compose.components.PortusWordButton
import sh.portus.designsystem.compose.components.dotMatrixBackground
import sh.portus.designsystem.compose.components.portusPressable
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.designsystem.compose.theme.accentSwatch
import sh.portus.presentation.common.AccentVariant
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.ThemeVariant
import sh.portus.presentation.common.ThumbnailPolicy
import sh.portus.presentation.settings.SettingsIntent
import sh.portus.presentation.settings.SettingsState
import sh.portus.ui.compose.common.graceLabel
import sh.portus.ui.compose.common.label
import sh.portus.ui.compose.common.toDesignAccent

@Composable
fun SettingsScreen(
    state: SettingsState,
    onIntent: (SettingsIntent) -> Unit,
    deviceAuthAvailable: Boolean,
    onToggleAppLock: (Boolean) -> Unit,
    appVersion: String,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val dot = PortusThemeTokens.dot

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = DockClearance + 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .weight(1f)
                .navigationBarsPadding(),
        ) {
            item(key = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 14.dp),
                ) {
                    PortusMicroLabel(text = "configuración del sistema", color = colors.textDim)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Ajustes",
                        style = dot.title,
                        color = colors.textPrimary,
                    )
                }
            }

            item(key = "grid") {
                PortusSectionLabel("Vista del explorador", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard(padded = true) {
                    CardTitle("Elementos por fila", "Lista (1) o cuadrícula (2–6) · también con pellizco en el explorador")
                    Spacer(Modifier.height(12.dp))
                    PortusSegmentedSelector(
                        options = (1..6).map { it to if (it == 1) "Lista" else "$it" },
                        selected = state.gridColumns,
                        onSelect = { onIntent(SettingsIntent.SetGridColumns(it)) },
                    )
                    Spacer(Modifier.height(16.dp))
                    CardTitle("Densidad vertical", "Ritmo y espacio entre filas")
                    Spacer(Modifier.height(10.dp))
                    PortusSegmentedSelector(
                        options = DensityVariant.entries.map { it to it.label() },
                        selected = state.density,
                        onSelect = { onIntent(SettingsIntent.SetDensity(it)) },
                    )
                }
            }

            item(key = "cells") {
                PortusSectionLabel("Filas y celdas", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard {
                    SettingSwitchRow(
                        title = "Mostrar archivos ocultos (.dotfiles)",
                        subtitle = "Incluye .env, .ssh, .well-known",
                        checked = state.showDotfiles,
                        onCheckedChange = { onIntent(SettingsIntent.SetShowDotfiles(it)) },
                    )
                    RowDivider()
                    SettingSwitchRow(
                        title = "Mostrar tamaño",
                        subtitle = "Alineado a la derecha en lista y en cuadrícula",
                        checked = state.showSize,
                        onCheckedChange = { onIntent(SettingsIntent.SetShowSize(it)) },
                    )
                    RowDivider()
                    SettingSwitchRow(
                        title = "Mostrar permisos",
                        subtitle = "Octal (644, 755…) en carpetas y cuadrícula",
                        checked = state.showPermissions,
                        onCheckedChange = { onIntent(SettingsIntent.SetShowPermissions(it)) },
                    )
                    RowDivider()
                    SettingSwitchRow(
                        title = "Insignia de extensión",
                        subtitle = "Etiqueta YML, TGZ, PNG… en vista cuadrícula",
                        checked = state.showExtensionBadge,
                        onCheckedChange = { onIntent(SettingsIntent.SetShowExtensionBadge(it)) },
                    )
                    RowDivider()
                    SettingSwitchRow(
                        title = "Numerar elementos",
                        subtitle = "Sin números, la lista muestra el tipo y la cuadrícula el tamaño o la fecha",
                        checked = state.showItemIndex,
                        onCheckedChange = { onIntent(SettingsIntent.SetShowItemIndex(it)) },
                    )
                    RowDivider()
                    SettingSwitchRow(
                        title = "Carpetas siempre primero",
                        subtitle = "Agrupar directorios antes de archivos",
                        checked = state.foldersFirst,
                        onCheckedChange = { onIntent(SettingsIntent.SetFoldersFirst(it)) },
                    )
                }
            }

            item(key = "thumbnails") {
                PortusSectionLabel("Miniaturas", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard(padded = true) {
                    CardTitle(
                        "Descargar miniaturas",
                        "Imágenes y primera página de PDF en caché local",
                    )
                    Spacer(Modifier.height(12.dp))
                    PortusSegmentedSelector(
                        options = ThumbnailPolicy.entries.map { it to it.label() },
                        selected = state.thumbnailPolicy,
                        onSelect = { onIntent(SettingsIntent.SetThumbnailPolicy(it)) },
                    )
                }
                Spacer(Modifier.height(10.dp))
                // Off for every file of a kind; a single file loses its own from the selection menu.
                val thumbnailsOn = state.thumbnailPolicy != ThumbnailPolicy.NEVER
                SettingsCard {
                    SettingSwitchRow(
                        title = "Imágenes",
                        subtitle = "JPG, PNG, WEBP, GIF, HEIC…",
                        checked = state.imageThumbnails,
                        onCheckedChange = { onIntent(SettingsIntent.SetImageThumbnails(it)) },
                        enabled = thumbnailsOn,
                    )
                    RowDivider()
                    SettingSwitchRow(
                        title = "PDF",
                        subtitle = "Primera página del documento",
                        checked = state.pdfThumbnails,
                        onCheckedChange = { onIntent(SettingsIntent.SetPdfThumbnails(it)) },
                        enabled = thumbnailsOn,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Para quitar la de un archivo concreto: selecciónalo y elige «Quitar miniatura» en «más».",
                    fontFamily = InstrumentSansFamily,
                    fontSize = 12.sp,
                    color = PortusThemeTokens.colors.textMuted,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }

            item(key = "appearance") {
                PortusSectionLabel("Apariencia", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard(padded = true) {
                    CardTitle("Superficie", "Auto sigue el modo claro u oscuro del teléfono")
                    Spacer(Modifier.height(12.dp))
                    PortusSegmentedSelector(
                        options = ThemeVariant.entries.map { it to it.label() },
                        selected = state.themeVariant,
                        onSelect = { onIntent(SettingsIntent.SetThemeVariant(it)) },
                    )
                    Spacer(Modifier.height(18.dp))
                    CardTitle("Color señal", "Carpetas, selección, progreso y acciones principales")
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                    ) {
                        AccentVariant.entries.forEach { accent ->
                            AccentSwatch(
                                accent = accent,
                                selected = state.accent == accent,
                                onClick = { onIntent(SettingsIntent.SetAccent(accent)) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "El icono de la app toma este color al salir de Portus. En algunos launchers hay que volver a ponerlo en la pantalla de inicio.",
                    fontFamily = InstrumentSansFamily,
                    fontSize = 12.sp,
                    color = PortusThemeTokens.colors.textMuted,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }

            item(key = "viewer") {
                PortusSectionLabel("Visor integrado", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard {
                    SettingSwitchRow(
                        title = "Abrir textos, imágenes y PDF en Portus",
                        subtitle = "Los logs grandes se leen desde el final sin descargarlos",
                        checked = state.inAppPreview,
                        onCheckedChange = { onIntent(SettingsIntent.SetInAppPreview(it)) },
                    )
                }
            }

            item(key = "transfers") {
                PortusSectionLabel("Descargas", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard(padded = true) {
                    CardTitle("Descargas y subidas a la vez", "Las vistas previas no ocupan plaza en la cola")
                    Spacer(Modifier.height(12.dp))
                    PortusSegmentedSelector(
                        options = (1..5).map { it to "$it" },
                        selected = state.maxConcurrentTransfers,
                        onSelect = { onIntent(SettingsIntent.SetMaxConcurrentTransfers(it)) },
                    )
                }
                Spacer(Modifier.height(10.dp))
                SettingsCard {
                    SettingSwitchRow(
                        title = "Reintentar y reanudar automáticamente",
                        subtitle = "Si se corta la red o la VPN, continúa desde el último bloque",
                        checked = state.autoRetryTransfers,
                        onCheckedChange = { onIntent(SettingsIntent.SetAutoRetryTransfers(it)) },
                    )
                }
            }

            item(key = "security") {
                PortusSectionLabel("Seguridad", modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(6.dp))
                SettingsCard {
                    SettingSwitchRow(
                        title = "Bloquear Portus con huella o PIN",
                        subtitle = if (deviceAuthAvailable) {
                            "Se solicita al abrir y al volver tras el tiempo elegido"
                        } else {
                            "Configura huella, rostro o PIN en el dispositivo para activarlo"
                        },
                        checked = state.appLockEnabled,
                        enabled = deviceAuthAvailable || state.appLockEnabled,
                        onCheckedChange = onToggleAppLock,
                    )
                    if (state.appLockEnabled) {
                        RowDivider()
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                            CardTitle("Volver a bloquear tras", "Tiempo en segundo plano antes de pedirlo otra vez")
                            Spacer(Modifier.height(10.dp))
                            PortusSegmentedSelector(
                                options = SettingsState.LOCK_GRACE_OPTIONS.map { it to graceLabel(it) },
                                selected = state.appLockGraceSeconds,
                                onSelect = { onIntent(SettingsIntent.SetAppLockGrace(it)) },
                            )
                        }
                    }
                }
            }

            item(key = "known-hosts-header") {
                PortusSectionLabel(
                    text = "servidores confiados",
                    trailing = state.knownHosts.size.toString().padStart(2, '0'),
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }

            if (state.knownHosts.isEmpty()) {
                item(key = "known-hosts-empty") {
                    Text(
                        text = "Aún no hay huellas SSH guardadas (se registran al aceptar TOFU).",
                        fontFamily = InstrumentSansFamily,
                        fontSize = 13.sp,
                        color = colors.textDim,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            } else {
                items(state.knownHosts, key = { "${it.host}:${it.port}" }) { kh ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(colors.surface)
                            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(
                                text = "${kh.host}:${kh.port}",
                                style = mono.code,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "${kh.algorithm} · ${kh.sha256}",
                                style = mono.meta,
                                color = colors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        PortusWordButton(
                            label = "revocar",
                            onClick = { onIntent(SettingsIntent.RevokeKnownHost(kh.host, kh.port)) },
                            color = colors.danger,
                            spoken = "Revocar ${kh.host}",
                        )
                    }
                }
            }

            item(key = "about") {
                Spacer(Modifier.height(6.dp))
                PortusDottedDivider(modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "PORTUS $appVersion · sh.portus",
                    style = mono.micro,
                    color = colors.textDim,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    padded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = PortusThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(colors.surface)
            .then(if (padded) Modifier.padding(16.dp) else Modifier),
        content = content,
    )
}

@Composable
private fun CardTitle(title: String, subtitle: String) {
    val colors = PortusThemeTokens.colors
    Text(
        text = title,
        fontFamily = InstrumentSansFamily,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = colors.textPrimary,
    )
    Spacer(Modifier.height(2.dp))
    Text(
        text = subtitle,
        fontFamily = InstrumentSansFamily,
        fontSize = 12.5.sp,
        color = colors.textMuted,
    )
}

@Composable
private fun RowDivider() {
    PortusDottedDivider(
        color = PortusThemeTokens.colors.borderSubtle,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun AccentSwatch(
    accent: AccentVariant,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val swatch = accentSwatch(accent.toDesignAccent(), colors.isDark)
    val checkTint = if (colors.isDark) Color(0xFF0B0B0A) else Color.White
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .portusPressable(CircleShape, onClick = onClick, role = Role.RadioButton)
                .semantics {
                    contentDescription = accent.label()
                    this.selected = selected
                }
                .clip(CircleShape)
                .then(
                    if (selected) Modifier.border(2.dp, colors.textPrimary, CircleShape) else Modifier,
                )
                .padding(5.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(swatch, CircleShape),
            ) {
                if (selected) {
                    Icon(
                        imageVector = PortusIcons.Check,
                        contentDescription = null,
                        tint = checkTint,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        PortusMicroLabel(
            text = accent.label(),
            color = if (selected) colors.textPrimary else colors.textDim,
            tight = true,
            // The swatch says its name. No wider than its share of the row, so all of them fit.
            modifier = Modifier.widthIn(max = 48.dp).clearAndSetSemantics {},
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val colors = PortusThemeTokens.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .portusPressable(
                RoundedCornerShape(20.dp),
                onClick = { onCheckedChange(!checked) },
                enabled = enabled,
                role = Role.Switch,
                pressedScale = 0.98f,
                inset = DpSize(6.dp, 6.dp),
            )
            .semantics { toggleableState = ToggleableState(checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontFamily = InstrumentSansFamily,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) colors.textPrimary else colors.textDim,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = InstrumentSansFamily,
                fontSize = 12.sp,
                color = colors.textMuted,
            )
        }
        PortusSwitch(checked = checked, enabled = enabled)
    }
}

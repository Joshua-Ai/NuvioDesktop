package com.nuvio.app.features.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.floatingNavigationGlowSupported
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NavigationBarSettingsSheet(
    isTablet: Boolean,
    selectedStyle: NavBarStyle,
    onStyleSelected: (NavBarStyle) -> Unit,
    glowEnabled: Boolean,
    onGlowChanged: (Boolean) -> Unit,
    defaultIconColorEnabled: Boolean = false,
    onDefaultIconColorEnabledChanged: (Boolean) -> Unit = {},
    defaultIconColor: Int = DEFAULT_NAV_BAR_ICON_COLOR,
    onDefaultIconColorChanged: (Int) -> Unit = {},
    onSaveDefaultIconColor: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = {
        // Persist the colour draft synchronously before dismissing.
        onSaveDefaultIconColor()
        scope.launch { dismissNuvioBottomSheet(sheetState, onDismiss) }
    }
    NuvioModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                Text(
                    text = stringResource(Res.string.settings_appearance_nav_bar_style),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
                NavigationBarPreview(
                    selectedStyle,
                    isTablet,
                    glowEnabled,
                    defaultIconColorOverride = if (defaultIconColorEnabled) {
                        Color(defaultIconColor or 0xFF000000.toInt())
                    } else {
                        null
                    },
                )
            }
            if (!isTablet) {
                NavBarStyle.entries.forEach { style ->
                    item(key = style.key) {
                        NuvioBottomSheetActionRow(
                            title = stringResource(style.labelRes),
                            onClick = { onStyleSelected(style) },
                            selected = style == selectedStyle,
                            modifier = Modifier.semantics {
                                role = Role.RadioButton
                                selected = style == selectedStyle
                            },
                            trailingContent = {
                                if (style == selectedStyle) {
                                    Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                                }
                            },
                        )
                    }
                }
            }
            item {
                AnimatedVisibility(floatingNavigationGlowSupported && selectedStyle != NavBarStyle.CLASSIC) {
                    Column {
                        NuvioBottomSheetDivider()
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_nav_bar_glow),
                            description = stringResource(Res.string.settings_nav_bar_glow_description),
                            checked = glowEnabled,
                            isTablet = isTablet,
                            onCheckedChange = onGlowChanged,
                        )
                    }
                }
            }
            if (selectedStyle != NavBarStyle.CLASSIC) {
                item {
                    NavBarDefaultIconColorSection(
                        isTablet = isTablet,
                        enabled = defaultIconColorEnabled,
                        onEnabledChanged = onDefaultIconColorEnabledChanged,
                        color = defaultIconColor,
                        onColorChanged = onDefaultIconColorChanged,
                    )
                }
            }
            item {
                NuvioPrimaryButton(
                    text = stringResource(Res.string.action_done),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    onClick = dismiss,
                )
            }
        }
    }
}

/**
 * Enhanced default (unselected) nav icon colour: switch + expandable
 * colour picker. Shared by the desktop top-bar/sidebar sheet and the
 * floating-nav sheet; colour edits are drafts persisted on dismiss.
 */
@Composable
internal fun NavBarDefaultIconColorSection(
    isTablet: Boolean,
    enabled: Boolean,
    onEnabledChanged: (Boolean) -> Unit,
    color: Int,
    onColorChanged: (Int) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var hexCode by rememberSaveable(color) {
        mutableStateOf(com.nuvio.app.core.ui.formatHexColor(color))
    }
    Column {
        NuvioBottomSheetDivider()
        SettingsSwitchRow(
            title = stringResource(Res.string.settings_nav_bar_default_icon_color),
            description = stringResource(
                Res.string.settings_nav_bar_default_icon_color_description,
            ),
            checked = enabled,
            isTablet = isTablet,
            onCheckedChange = { value ->
                if (!value) expanded = false
                onEnabledChanged(value)
            },
        )
        AnimatedVisibility(visible = enabled) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                Res.string.settings_nav_bar_default_icon_color_change,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(
                                if (expanded) {
                                    Res.string.settings_nav_bar_default_icon_color_collapse
                                } else {
                                    Res.string.settings_nav_bar_default_icon_color_expand
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                AnimatedVisibility(visible = expanded) {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        ThemeColorPicker(
                            color = color,
                            colorIndex = 0,
                            onColorChanged = { value ->
                                hexCode = com.nuvio.app.core.ui.formatHexColor(value)
                                onColorChanged(value)
                            },
                        )
                        // Hex entry (Enhanced parity), reusing the custom
                        // theme hex strings; invalid input shows the error
                        // and leaves the colour untouched.
                        val hexLabel = stringResource(Res.string.custom_theme_hex_title)
                        Text(
                            text = hexLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        com.nuvio.app.core.ui.NuvioInputField(
                            value = hexCode,
                            onValueChange = { value ->
                                hexCode = value
                                com.nuvio.app.core.ui.parseHexColor(value)
                                    ?.let(onColorChanged)
                            },
                            placeholder = "#FFFFFF",
                            modifier = Modifier.semantics { contentDescription = hexLabel },
                        )
                        if (com.nuvio.app.core.ui.parseHexColor(hexCode) == null) {
                            Text(
                                text = stringResource(Res.string.custom_theme_hex_error),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}

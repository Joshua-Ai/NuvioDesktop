package com.nuvio.app.features.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.nuvio.app.core.logging.InAppLogLevel
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs_description
import nuvio.composeapp.generated.resources.settings_advanced_debugging_clear_logs
import nuvio.composeapp.generated.resources.settings_advanced_debugging_clear_logs_description
import nuvio.composeapp.generated.resources.settings_advanced_debugging_copy_logs
import nuvio.composeapp.generated.resources.settings_advanced_debugging_copy_logs_description
import nuvio.composeapp.generated.resources.settings_advanced_debugging_empty
import nuvio.composeapp.generated.resources.settings_advanced_debugging_filter_all
import nuvio.composeapp.generated.resources.settings_advanced_debugging_filter_category
import nuvio.composeapp.generated.resources.settings_advanced_debugging_filter_level
import nuvio.composeapp.generated.resources.settings_advanced_debugging_log_viewer_description
import nuvio.composeapp.generated.resources.settings_advanced_debugging_no_filter_matches
import nuvio.composeapp.generated.resources.settings_advanced_debugging_showing_logs
import nuvio.composeapp.generated.resources.settings_advanced_section_debugging
import org.jetbrains.compose.resources.stringResource

private const val ALL_FILTER_VALUE = "__all__"

// Lower than Enhanced's 500: rendering hundreds of monospace lines is the
// expensive part on low-end hardware, and the buffer itself is capped too.
private const val MAX_DISPLAYED_LOG_LINES = 300
private const val MAX_DISPLAYED_LINE_CHARS = 300

/**
 * Advanced -> Debugging section, ported from Enhanced's DebugLogsSettingsPage.
 *
 * Desktop adaptation: embedded inline in Advanced settings (no separate
 * destination). Capture is off by default (see [InAppLogger]); the viewer
 * is only composed while capturing or while captured lines are retained.
 */
@Composable
internal fun DebugLogsSettingsSection(isTablet: Boolean) {
    val captureEnabled by InAppLogger.captureEnabled.collectAsStateWithLifecycle()
    // Only the count is observed here; the viewer below collects the entries
    // themselves, and only while it is actually shown.
    val retainedCount by remember {
        InAppLogger.entries.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)

    SettingsSection(
        title = stringResource(Res.string.settings_advanced_section_debugging),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_advanced_debug_logs),
                description = stringResource(Res.string.settings_advanced_debug_logs_description),
                checked = captureEnabled,
                isTablet = isTablet,
                onCheckedChange = InAppLogger::setCaptureEnabled,
            )
            // Viewer appears while capturing, and stays available after
            // capture is switched off so the captured lines can still be
            // copied; clearing the buffer collapses it again.
            if (captureEnabled || retainedCount > 0) {
                DebugLogViewer(isTablet = isTablet)
            }
        }
    }
}

@Composable
private fun DebugLogViewer(isTablet: Boolean) {
    val clipboardManager = LocalClipboardManager.current
    val logEntries by InAppLogger.entries.collectAsStateWithLifecycle()
    var selectedCategory by rememberSaveable { mutableStateOf(ALL_FILTER_VALUE) }
    var selectedLevel by rememberSaveable { mutableStateOf(ALL_FILTER_VALUE) }

    val categoryOptions = remember(logEntries, selectedCategory) {
        buildList {
            add(ALL_FILTER_VALUE)
            addAll(logEntries.mapTo(HashSet()) { it.category }.sorted())
            if (selectedCategory != ALL_FILTER_VALUE && selectedCategory !in this) {
                add(selectedCategory)
            }
        }
    }
    val levelOptions = remember {
        buildList {
            add(ALL_FILTER_VALUE)
            addAll(InAppLogLevel.entries.map { it.label })
        }
    }
    val filteredEntries = remember(logEntries, selectedCategory, selectedLevel) {
        logEntries.filter { entry ->
            (selectedCategory == ALL_FILTER_VALUE || entry.category == selectedCategory) &&
                (selectedLevel == ALL_FILTER_VALUE || entry.level.label == selectedLevel)
        }
    }
    val displayedEntries = remember(filteredEntries) { filteredEntries.takeLast(MAX_DISPLAYED_LOG_LINES) }
    // Entries are already redacted at capture time, so copy is safe as-is.
    val logText = remember(displayedEntries) { displayedEntries.joinToString(separator = "\n") { it.line } }
    val displayedText = remember(displayedEntries) {
        displayedEntries.joinToString(separator = "\n") { entry ->
            if (entry.line.length <= MAX_DISPLAYED_LINE_CHARS) {
                entry.line
            } else {
                entry.line.take(MAX_DISPLAYED_LINE_CHARS) + "…"
            }
        }
    }
    val viewerText = when {
        logEntries.isEmpty() -> stringResource(Res.string.settings_advanced_debugging_empty)
        filteredEntries.isEmpty() -> stringResource(Res.string.settings_advanced_debugging_no_filter_matches)
        else -> displayedText
    }

    SettingsGroupDivider(isTablet = isTablet)
    DebugLogFilterPanel(
        categoryOptions = categoryOptions,
        selectedCategory = selectedCategory,
        onCategorySelected = { selectedCategory = it },
        levelOptions = levelOptions,
        selectedLevel = selectedLevel,
        onLevelSelected = { selectedLevel = it },
        isTablet = isTablet,
    )
    SettingsGroupDivider(isTablet = isTablet)
    SettingsNavigationRow(
        title = stringResource(Res.string.settings_advanced_debugging_copy_logs),
        description = stringResource(
            Res.string.settings_advanced_debugging_copy_logs_description,
            displayedEntries.size,
        ),
        enabled = displayedEntries.isNotEmpty(),
        isTablet = isTablet,
        onClick = { clipboardManager.setText(AnnotatedString(logText)) },
    )
    SettingsGroupDivider(isTablet = isTablet)
    SettingsNavigationRow(
        title = stringResource(Res.string.settings_advanced_debugging_clear_logs),
        description = stringResource(Res.string.settings_advanced_debugging_clear_logs_description),
        enabled = logEntries.isNotEmpty(),
        isTablet = isTablet,
        onClick = InAppLogger::clear,
    )
    SettingsGroupDivider(isTablet = isTablet)
    DebugLogTextPanel(
        text = viewerText,
        isEmpty = logEntries.isEmpty() || filteredEntries.isEmpty(),
        displayedCount = displayedEntries.size,
        filteredCount = filteredEntries.size,
        retainedCount = logEntries.size,
        retainedLimit = InAppLogger.maxRetainedEntries,
        isTablet = isTablet,
    )
}

@Composable
private fun DebugLogFilterPanel(
    categoryOptions: List<String>,
    selectedCategory: String,
    onCategorySelected: (String) -> Unit,
    levelOptions: List<String>,
    selectedLevel: String,
    onLevelSelected: (String) -> Unit,
    isTablet: Boolean,
) {
    Column(
        modifier = Modifier.padding(
            horizontal = if (isTablet) 20.dp else 16.dp,
            vertical = 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DebugLogFilterRow(
            title = stringResource(Res.string.settings_advanced_debugging_filter_category),
            options = categoryOptions,
            selectedOption = selectedCategory,
            onSelected = onCategorySelected,
        )
        DebugLogFilterRow(
            title = stringResource(Res.string.settings_advanced_debugging_filter_level),
            options = levelOptions,
            selectedOption = selectedLevel,
            onSelected = onLevelSelected,
        )
    }
}

@Composable
private fun DebugLogFilterRow(
    title: String,
    options: List<String>,
    selectedOption: String,
    onSelected: (String) -> Unit,
) {
    val horizontalScrollState = rememberScrollState()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.nuvio.colors.textMuted,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(horizontalScrollState),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                Chip(
                    label = option.toFilterLabel(),
                    selected = option == selectedOption,
                    onClick = { onSelected(option) },
                )
            }
        }
    }
}

@Composable
private fun DebugLogTextPanel(
    text: String,
    isEmpty: Boolean,
    displayedCount: Int,
    filteredCount: Int,
    retainedCount: Int,
    retainedLimit: Int,
    isTablet: Boolean,
) {
    val verticalScrollState = rememberScrollState()
    val horizontalScrollState = rememberScrollState()
    val colors = MaterialTheme.nuvio.colors

    SelectionContainer {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (isTablet) 320.dp else 260.dp, max = if (isTablet) 560.dp else 420.dp)
                .horizontalScroll(horizontalScrollState)
                .verticalScroll(verticalScrollState)
                .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 16.dp),
        ) {
            Text(
                text = text,
                modifier = Modifier.widthIn(min = if (isTablet) 920.dp else 760.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (isEmpty) colors.textMuted else colors.textPrimary,
                fontFamily = FontFamily.Monospace,
                softWrap = false,
            )
        }
    }
    Spacer(modifier = Modifier.height(2.dp))
    Text(
        text = stringResource(
            Res.string.settings_advanced_debugging_showing_logs,
            displayedCount,
            filteredCount,
            retainedCount,
            retainedLimit,
        ),
        modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = colors.textMuted,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = stringResource(Res.string.settings_advanced_debugging_log_viewer_description),
        modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = colors.textMuted,
    )
    Spacer(modifier = Modifier.height(16.dp))
}

@Composable
private fun String.toFilterLabel(): String =
    if (this == ALL_FILTER_VALUE) {
        stringResource(Res.string.settings_advanced_debugging_filter_all)
    } else {
        this
    }

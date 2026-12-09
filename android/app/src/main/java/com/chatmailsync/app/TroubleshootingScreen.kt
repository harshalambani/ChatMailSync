@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.chatmailsync.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * UX-14: the four rows that used to be Advanced's "Testing & tools" section,
 * on a screen of their own. Same ids, titles, subtitles and behaviour as
 * before: Test run's switch, Test connection with its live result line, Sync
 * log, and Run setup again. Reached from Settings' "Troubleshooting" row.
 */
@Composable
fun TroubleshootingScreen(
    onBack: () -> Unit,
    backLabel: String = "Settings",
    onOpenSyncLog: () -> Unit,
    onRunSetupAgain: () -> Unit = {},
    dryRunDefault: Boolean,
    onDryRunDefaultChange: (Boolean) -> Unit,
    onTestConnection: ((String) -> Unit) -> Unit,
) {
    var testResult by remember { mutableStateOf<String?>(null) }
    // True from the moment the row is tapped until a result (success,
    // failure or timeout) arrives -- also what stops a second tap starting a
    // second check while one is already running.
    var testingConnection by remember { mutableStateOf(false) }

    Scaffold(
        // Zero, deliberately: see SettingsScreen.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatMailTopBar(
                title = "Troubleshooting",
                backLabel = backLabel,
                onBack = onBack,
            )
        },
    ) { padding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .fadingEdges(scrollState, MaterialTheme.colorScheme.background)
                .verticalScrollbar(scrollState)
                .verticalScroll(scrollState)
                .padding(bottom = 16.dp),
        ) {
            TROUBLESHOOTING_ROWS.forEachIndexed { index, row ->
                when (row.id) {
                    "test_run" -> SettingsListRow(
                        icon = Icons.Filled.CheckCircle,
                        title = "Test run",
                        subtitle = "Rehearse without sending. Shows what would happen, " +
                            "writes nothing to your mailbox. Stays on until you turn it off.",
                        kind = SubtitleKind.PLAIN,
                        onClick = { onDryRunDefaultChange(!dryRunDefault) },
                        chevron = false,
                        trailing = {
                            Switch(checked = dryRunDefault, onCheckedChange = onDryRunDefaultChange)
                        },
                    )

                    "test_connection" -> SettingsListRow(
                        icon = Icons.Filled.MailOutline,
                        title = "Test connection",
                        // Directly in the row, always -- the same spot
                        // whether it is the in-progress line or the result.
                        subtitle = testResult ?: "Check that the mail server accepts your sign-in",
                        kind = SubtitleKind.PLAIN,
                        enabled = !testingConnection,
                        chevron = false,
                        onClick = {
                            testingConnection = true
                            testResult = "Testing connection…"
                            onTestConnection { result ->
                                testingConnection = false
                                testResult = result
                            }
                        },
                    )

                    "sync_log" -> SettingsListRow(
                        icon = Icons.Filled.List,
                        title = "Sync log",
                        subtitle = "What each sync did, run by run",
                        kind = SubtitleKind.PLAIN,
                        onClick = onOpenSyncLog,
                    )

                    // Re-opens the first-run walkthrough on demand without
                    // resetting anything: an existing mailbox, folder or
                    // interval only changes if the walkthrough is
                    // completed with new values.
                    "run_setup_again" -> SettingsListRow(
                        icon = Icons.Filled.Refresh,
                        title = "Run setup again",
                        subtitle = "Goes through mail setup and auto-import again. " +
                            "Nothing is cleared unless you choose to change it.",
                        kind = SubtitleKind.PLAIN,
                        onClick = onRunSetupAgain,
                    )
                }
                if (index != TROUBLESHOOTING_ROWS.lastIndex) {
                    HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
                }
            }
        }
    }
}

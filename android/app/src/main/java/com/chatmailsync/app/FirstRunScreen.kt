@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.chatmailsync.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Clamp to [1, 4] for the outer first-run steps.
 *
 * Kept as a pure function, not inlined into the step-change lambdas, so a
 * back-past-1 or next-past-4 mistake is a unit test away from being caught
 * rather than something only a manual click-through would notice. */
internal fun firstRunStepBack(step: Int): Int = (step - 1).coerceAtLeast(1)

internal fun firstRunStepForward(step: Int): Int = (step + 1).coerceAtMost(4)

/** Step 4's "Turn on" is disabled until a folder is actually chosen -- a
 * blank/null watched-folder URI has nothing for WatchFolderWorker to read,
 * so offering the button before then would just fail silently later. */
internal fun canEnableAutoImportFromFirstRun(watchedFolderUri: String?): Boolean =
    !watchedFolderUri.isNullOrBlank()

/** The outer four step titles, next to the "Step N of 4" label on every step
 * but step 1 (the welcome screen carries no counter). Step 2 hands the rest
 * of its screen to MailSetupWizardScreen with its own counter switched off
 * (showStepCounter = false), so only this one outer "Step 2 of 4" label is
 * drawn, not two disagreeing ones.
 *
 * Kept free of the words first-run may never ask about (D7): no cut-off, no
 * chunk size, no after-import policy, no "Me" field. See
 * FirstRunStepTitlesTest. */
internal val FIRST_RUN_STEP_TITLES = listOf(
    "Welcome",
    "Connect your mailbox",
    "Share your first chat",
    "Keep it automatic?",
)

/**
 * Where the mailbox step (outer step 2) goes once it finishes, for someone
 * who restored an existing archive on this same first-run welcome step.
 *
 * They already have chats and have already sent their history once, so
 * steps 3 ("Share your first chat") and 4 ("Keep it automatic?") ask about
 * things that already happened -- null (finish first-run entirely, the same
 * path "Set up later"/"Not now" use) skips both rather than showing either.
 * Anyone who did not restore keeps the normal path onward to step 3.
 *
 * Kept as a pure function, same reasoning as [firstRunStepForward]: a wrong
 * branch here is a unit test away from being caught instead of only a
 * manual click-through noticing steps 3/4 reappearing after a restore.
 */
internal fun firstRunNextStepAfterMailbox(restored: Boolean): Int? = if (restored) null else 3

/**
 * The outer step-counter label shown above the mailbox step (outer step 2).
 *
 * Ordinarily "Step N of 4 - <title>", matching [FIRST_RUN_STEP_TITLES] and
 * the "Step 2 of 4" counters steps 3 and 4 use. For someone who just
 * restored an existing archive on the welcome step, the mailbox step is the
 * last thing first-run asks of them (see [firstRunNextStepAfterMailbox]),
 * so a "2 of 4" counter would promise two more steps that are never shown --
 * this drops the count entirely for that one case.
 */
internal fun firstRunStepLabel(step: Int, restored: Boolean): String =
    if (step == 2 && restored) {
        "Finish restoring - enter your app password"
    } else {
        "Step $step of 4 - ${FIRST_RUN_STEP_TITLES[step - 1]}"
    }

/**
 * The four-step guided path a brand-new install lands on (D7): welcome,
 * connect a mailbox, share one chat, and decide whether to automate the
 * rest. Everything here reuses an existing screen or an existing pref/worker
 * rather than inventing a second copy:
 *  - step 2 is the existing MailSetupWizardScreen with its own step counter
 *    turned off (showStepCounter = false) so this screen's own "Step 2 of 4"
 *    label is the only one drawn;
 *  - step 3's "chat arrived?" status is the same inboxFiles queue Home
 *    shows, and "Do a test run" is the same dry-run path Home's Sync-now
 *    offers;
 *  - step 4's folder/interval controls are the same AppPrefs-backed state
 *    Settings' "Watched folder" section reads and writes.
 *
 * Nothing here is a dialog or a bottom sheet -- every step draws in the main
 * window, matching the rest of the app.
 */
@Composable
fun FirstRunScreen(
    onSetUpLater: () -> Unit,
    // Step 2 - identical params to MailSetupWizardScreen itself.
    imapProviders: List<ImapProviderInfo>,
    stagePlan: List<WizardStage>,
    initialProvider: String,
    initialEmail: String,
    onConnect: (String, String, Int, String, String, StageListener, (Boolean, String) -> Unit) -> Unit,
    // Step 3 - the existing inbox queue and dry-run trigger.
    queuedChatCount: Int,
    onDoTestRun: () -> Unit,
    // Step 4 - the existing watched-folder controls.
    watchedFolderUri: String?,
    onChooseFolder: () -> Unit,
    watchIntervalMinutes: Long,
    onWatchIntervalChange: (Long) -> Unit,
    onTurnOn: () -> Unit,
    onNotNow: () -> Unit,
    // True when this launch is "Run setup again" (H7) over an already-
    // connected mailbox, not a fresh install -- lets step 2 offer "Keep
    // current mailbox" instead of steering the user through reconnecting
    // one that already works.
    hasExistingMailbox: Boolean = false,
    // Batch 7 follow-up: the welcome step's "Moving from another phone?
    // Restore from a backup" option. Only ever true on a genuine fresh
    // install (see shouldOfferRestoreOnFirstRun in MainActivity) -- "Run
    // setup again" (H7) never passes true here, restoring already lives on
    // the Backup & restore screen for that path.
    offerRestore: Boolean = false,
    migrationBusy: Boolean = false,
    migrationStatus: String? = null,
    // Batch 7b: same "what got restored" detail Backup & restore shows,
    // reused here rather than a second copy of the restore-confirmation UI.
    migrationSuccess: Boolean? = null,
    migrationRestoredLines: List<String> = emptyList(),
    migrationNotRestoredLines: List<String> = emptyList(),
    onRestoreFromBackup: () -> Unit = {},
    // UX-01: set only when this is "Run setup again" (cameFrom != null); the
    // welcome step then shows a labelled back. Null on a fresh install, where
    // there is nowhere to go back to.
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
) {
    var step by rememberSaveable { mutableStateOf(1) }
    // Which sub-step MailSetupWizardScreen (step 2) opens on. Stays 0 (its
    // own default -- the provider picker) for every ordinary path through
    // this screen; only a successful first-run restore's "Continue" sets it
    // to 2 ("Sign in", where the app password is entered), since a restore
    // already answered the provider/email questions steps 0-1 exist to ask.
    var wizardInitialStep by remember { mutableStateOf(0) }
    // Non-secret: which finish-first-run branch the mailbox step should take
    // once it's done, and whether its outer label should drop the "of 4"
    // count. Set only by a genuine successful restore's "Continue" (see
    // onContinueAfterRestore below); rememberSaveable so it survives a
    // rotation the same as [step] and [wizardInitialStep] -- otherwise a
    // rotation mid-mailbox-step would fall back to the normal step-3 routing
    // for someone who restored.
    var restoredOnFirstRun by rememberSaveable { mutableStateOf(false) }

    fun finishOrAdvanceFromMailboxStep() {
        val next = firstRunNextStepAfterMailbox(restoredOnFirstRun)
        if (next == null) onSetUpLater() else step = next
    }

    when (step) {
        1 -> FirstRunWelcomeStep(
            backLabel = backLabel,
            onBack = onBack,
            onGetStarted = { step = firstRunStepForward(step) },
            onSetUpLater = onSetUpLater,
            offerRestore = offerRestore,
            migrationBusy = migrationBusy,
            migrationStatus = migrationStatus,
            migrationSuccess = migrationSuccess,
            migrationRestoredLines = migrationRestoredLines,
            migrationNotRestoredLines = migrationNotRestoredLines,
            onRestoreFromBackup = onRestoreFromBackup,
            onContinueAfterRestore = {
                wizardInitialStep = 2
                restoredOnFirstRun = true
                step = firstRunStepForward(step)
            },
        )
        2 -> Column(modifier = Modifier.fillMaxSize()) {
            // The wizard draws its own top bar; its own "Step n of 4" (n up to
            // 4, for its four internal sub-steps) is switched off below so this
            // single label is the only step counter on screen, consistent with
            // steps 3 and 4 -- except in restored mode, where there is no "of
            // 4" to draw at all (see firstRunStepLabel).
            Text(
                firstRunStepLabel(2, restoredOnFirstRun),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                MailSetupWizardScreen(
                    onExit = { step = firstRunStepBack(step) },
                    onDone = { finishOrAdvanceFromMailboxStep() },
                    imapProviders = imapProviders,
                    stagePlan = stagePlan,
                    initialProvider = initialProvider,
                    initialEmail = initialEmail,
                    onConnect = onConnect,
                    showStepCounter = false,
                    hasExistingMailbox = hasExistingMailbox,
                    onKeepCurrentMailbox = { finishOrAdvanceFromMailboxStep() },
                    initialStep = wizardInitialStep,
                )
            }
        }
        3 -> FirstRunShareChatStep(
            onBack = { step = firstRunStepBack(step) },
            queuedChatCount = queuedChatCount,
            onDoTestRun = onDoTestRun,
            onContinue = { step = firstRunStepForward(step) },
            onSkip = { step = firstRunStepForward(step) },
        )
        4 -> FirstRunAutomaticStep(
            onBack = { step = firstRunStepBack(step) },
            watchedFolderUri = watchedFolderUri,
            onChooseFolder = onChooseFolder,
            watchIntervalMinutes = watchIntervalMinutes,
            onWatchIntervalChange = onWatchIntervalChange,
            onTurnOn = onTurnOn,
            onNotNow = onNotNow,
        )
    }
}

/** UX-09: the welcome step's "What you get" block (heading, bullets, then the app-password line). */
internal const val WELCOME_WHAT_YOU_GET_HEADING = "What you get"

/** Splits a bullet line (bullet escape, space, text) into the glyph plus its space, and the text. */
internal fun splitWelcomeBullet(bullet: String): Pair<String, String> =
    bullet.substring(0, 2) to bullet.substring(2)

internal val WELCOME_WHAT_YOU_GET_BULLETS: List<String> = listOf(
    "\u2022 A WhatsApp folder in your mailbox, with one folder for each chat",
    "\u2022 One email per day of conversation, with photos and files if you export with media",
    "\u2022 Searchable like any other mail, and stored by your mail provider",
)
internal const val WELCOME_APP_PASSWORD_LINE =
    "Setup needs an app password from your mail provider. It takes a few minutes, " +
        "and the app shows you where to make one."

@Composable
private fun FirstRunWelcomeStep(
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    onGetStarted: () -> Unit,
    onSetUpLater: () -> Unit,
    offerRestore: Boolean = false,
    migrationBusy: Boolean = false,
    migrationStatus: String? = null,
    migrationSuccess: Boolean? = null,
    migrationRestoredLines: List<String> = emptyList(),
    migrationNotRestoredLines: List<String> = emptyList(),
    onRestoreFromBackup: () -> Unit = {},
    onContinueAfterRestore: () -> Unit = {},
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatMailTopBar(
                title = "Chat Mail Sync",
                showConnection = false,
                backLabel = backLabel,
                onBack = if (backLabel != null) onBack else null,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Chat Mail Sync archives your WhatsApp chats into your own mailbox. " +
                    "Nothing leaves your phone except straight to that mailbox, with no " +
                    "server or company in between.",
                style = MaterialTheme.typography.bodyMedium,
            )
            // UX-09: what the archive looks like and where it goes, under the
            // intro and above the buttons. The wording lives in the WELCOME_*
            // constants so a unit test can read what the screen draws.
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(WELCOME_WHAT_YOU_GET_HEADING, style = MaterialTheme.typography.titleSmall)
                // UX-10: hanging indent, so a second line starts under the text.
                WELCOME_WHAT_YOU_GET_BULLETS.forEach { bullet ->
                    val (glyph, body) = splitWelcomeBullet(bullet)
                    Row {
                        Text(glyph, style = MaterialTheme.typography.bodyMedium)
                        Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
            }
            Text(WELCOME_APP_PASSWORD_LINE, style = MaterialTheme.typography.bodyMedium)
            // "Get started" stays the primary action either way -- restoring
            // is a quieter option below it, not a fork in the road.
            Button(onClick = onGetStarted, modifier = Modifier.fillMaxWidth()) {
                Text("Get started")
            }
            TextButton(onClick = onSetUpLater, modifier = Modifier.fillMaxWidth()) {
                Text("Set up later")
            }
            if (offerRestore) {
                // Never a dialog/pop-up: the result of a restore attempt --
                // success, failure, already-imported -- draws inline on this
                // same step, same as Backup & restore's own screen does.
                if (!migrationBusy && migrationStatus != null) {
                    val restored = restoreOutcomeIsSuccess(migrationSuccess)
                    Text(
                        migrationStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (restored) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    // Batch 7b: "and some confirmation - that what all got
                    // restored" -- the same restore-confirmation detail
                    // Backup & restore shows, drawn here too since a restore
                    // can start from this welcome step as well. Empty for
                    // failure/already-imported (see Migration.RestoreOutcome),
                    // so nothing extra draws for those.
                    if (restored) {
                        if (migrationRestoredLines.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                migrationRestoredLines.forEach { line ->
                                    Text(
                                        "• $line",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (migrationNotRestoredLines.isNotEmpty()) {
                            Text(
                                "Not restored:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                migrationNotRestoredLines.forEach { line ->
                                    Text(
                                        "• $line",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Button(onClick = onContinueAfterRestore, modifier = Modifier.fillMaxWidth()) {
                            Text("Continue")
                        }
                    }
                }
                val restoreSucceeded = !migrationBusy && restoreOutcomeIsSuccess(migrationSuccess)
                if (!restoreSucceeded) {
                    TextButton(
                        onClick = onRestoreFromBackup,
                        enabled = !migrationBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (migrationBusy) "Restoring..." else "Moving from another phone? Restore from a backup")
                    }
                }
            }
        }
    }
}

@Composable
private fun FirstRunShareChatStep(
    onBack: () -> Unit,
    queuedChatCount: Int,
    onDoTestRun: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatMailTopBar(
                title = FIRST_RUN_STEP_TITLES[2],
                subtitle = "Step 3 of 4",
                showConnection = false,
                backLabel = "Previous step",
                onBack = onBack,
            )
        },
    ) { padding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "In WhatsApp, open a chat and tap the menu. Choose More, then Export chat, " +
                    "and pick Chat Mail Sync from the list that comes up.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                if (queuedChatCount == 0) {
                    "Waiting for a chat to arrive."
                } else {
                    "${plural(queuedChatCount, "chat")} waiting."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (queuedChatCount == 0) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.tertiary
                },
            )
            if (queuedChatCount > 0) {
                OutlinedButton(onClick = onDoTestRun, modifier = Modifier.fillMaxWidth()) {
                    Text("Do a test run")
                }
                Button(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
                    Text("Continue")
                }
            }
            TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth()) {
                Text("Skip for now")
            }
        }
    }
}

@Composable
private fun FirstRunAutomaticStep(
    onBack: () -> Unit,
    watchedFolderUri: String?,
    onChooseFolder: () -> Unit,
    watchIntervalMinutes: Long,
    onWatchIntervalChange: (Long) -> Unit,
    onTurnOn: () -> Unit,
    onNotNow: () -> Unit,
) {
    var intervalMenuOpen by remember { mutableStateOf(false) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatMailTopBar(
                title = FIRST_RUN_STEP_TITLES[3],
                subtitle = "Step 4 of 4",
                showConnection = false,
                backLabel = "Previous step",
                onBack = onBack,
            )
        },
    ) { padding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Pick a folder and Chat Mail Sync can pick up new exports on its own, on " +
                    "the schedule below, instead of you opening the app each time." +
                    if (watchedFolderUri == null) {
                        " Not Downloads itself, Android refuses that; a folder inside it works."
                    } else {
                        ""
                    },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                watchedFolderUri?.let { android.net.Uri.parse(it).lastPathSegment ?: it }
                    ?: "No folder chosen",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = onChooseFolder, modifier = Modifier.fillMaxWidth()) {
                Text(if (watchedFolderUri == null) "Choose folder" else "Change folder")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Check every", style = MaterialTheme.typography.bodyMedium)
                Box {
                    OutlinedButton(onClick = { intervalMenuOpen = true }) {
                        Text(
                            WATCH_INTERVAL_LABELS.firstOrNull { it.first == watchIntervalMinutes }?.second
                                ?: "Every $watchIntervalMinutes min",
                        )
                    }
                    DropdownMenu(expanded = intervalMenuOpen, onDismissRequest = { intervalMenuOpen = false }) {
                        WATCH_INTERVAL_LABELS.forEach { (minutes, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = { onWatchIntervalChange(minutes); intervalMenuOpen = false },
                            )
                        }
                    }
                }
            }
            Button(
                onClick = onTurnOn,
                enabled = canEnableAutoImportFromFirstRun(watchedFolderUri),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Turn on")
            }
            TextButton(onClick = onNotNow, modifier = Modifier.fillMaxWidth()) {
                Text("Not now")
            }
        }
    }
}

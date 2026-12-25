@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.chatmailsync.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.net.URLEncoder
import java.util.Calendar

/** Mirrors CoreApi.imapProviders(), itself a mirror of
 * src/config.py's IMAP_PROVIDERS — [host] is "" for "custom" (no preset).
 * Kept top-level here (not private) because MainActivity.kt also
 * instantiates/populates it when loading the provider list from the core. */
data class ImapProviderInfo(val key: String, val label: String, val host: String, val port: Int)

/** Whether the Host/Port fields are shown at all. They only carry meaning
 * for a custom server — every known provider fills them in automatically
 * and locks them (see the `enabled = imapProvider == "custom"` fields
 * below) — so showing two disabled, pre-filled fields for Gmail/Yahoo/
 * iCloud/AOL/Fastmail was clutter with no decision behind it. Pure so it
 * can be tested without standing up the screen. */
internal fun showCustomServerFields(provider: String): Boolean = provider == "custom"

// Moved here with the rest of the account UI it labels; MainActivity.kt uses
// it too (mail-account summary line).
//
// The label names the SCOPE, not just the mechanism. Since v2.0.0 there is
// one entry, because there is one backend -- Google sign-in was removed (see
// AppPrefs.LEGACY_MAIL_BACKEND_GMAIL_OAUTH). The map shape is kept rather
// than collapsed to a constant so a second backend is an added line here
// rather than a UI rewrite.
val BACKEND_LABELS = mapOf(
    AppPrefs.MAIL_BACKEND_IMAP to "Any provider (IMAP app password)",
)

// Batch 3b: iCloud and AOL are promoted as "should work" presets without
// having been run through an end-to-end test on this app yet (unlike Gmail
// and Yahoo, which have). This is the short qualifier shown next to their
// name in the picker, on both the wizard and the mail account screen, so
// that promotion never reads as a tested claim it cannot back up.
internal val PROVIDER_TIER2_NOTE = mapOf(
    "icloud" to "Should work, not tested yet",
    "aol" to "Should work, not tested yet",
)

// Official, human-verified "create an app password" pages, one per
// src/config.py IMAP_PROVIDERS key. Verified by fetching each URL and
// confirming it is the provider's own current app-password help page
// (see task report for verification notes) — do not swap in an
// unverified link, these go stale often as providers redesign support
// sites. "custom" has no entry: there's no provider to link to, so the
// UI falls back to generic guidance instead.
internal val APP_PASSWORD_HELP_URLS = mapOf(
    "gmail" to "https://support.google.com/accounts/answer/185833",
    "yahoo" to "https://help.yahoo.com/kb/SLN15241.html",
    "icloud" to "https://support.apple.com/en-us/102654",
    "fastmail" to "https://www.fastmail.help/hc/en-us/articles/360058752854-App-passwords",
    // No AOL entry here deliberately: there is no analogous, independently
    // confirmed AOL app-password help URL the way there is for the other
    // providers (see task notes) — omitted rather than guessed, same as
    // "custom" already does below.
)

internal val APP_PASSWORD_HELP_TEXT = mapOf(
    "gmail" to "Gmail app passwords are generated from your Google Account's security settings (requires 2-Step Verification to be on).",
    // In-app route first (D2 follow-up): most people setting this up have the
    // Yahoo Mail app installed already, and that is the faster path. The
    // browser route stays as the fallback for anyone who doesn't.
    // TODO(2.2.0 Batch 6): confirm exact Yahoo Mail app menu path on the Nord
    "yahoo" to "You can create one inside the Yahoo Mail app, in your account security settings. You " +
        "can also do this from a browser, on Yahoo's account security page.",
    "icloud" to "iCloud app-specific passwords are generated at appleid.apple.com, under Sign-In and Security. " +
        "Note that the free iCloud plan includes only 5 GB of storage, which a chat archive with photos " +
        "and videos can fill.",
    "fastmail" to "Fastmail app passwords are generated from Settings > Password & Security in your Fastmail account.",
    // Batch 3b: generic wording only -- no AOL-specific menu path has been
    // confirmed, so this doesn't invent one.
    "aol" to "Create an app password in your AOL account security settings.",
)

// Bump this string (to the month/year you actually re-checked the steps
// below) any time APP_PASSWORD_STEPS_GMAIL is edited. It's rendered next to the steps so a user whose provider has since
// changed its menus knows to trust the "Ask Google" / help-page buttons over
// this in-app text rather than assume the app is simply wrong.
internal const val APP_PASSWORD_STEPS_REVIEWED = "August 2026"

// Derived from support.google.com/accounts/answer/185833 (fetched and read
// directly — see task report). That page does not itself enumerate numbered
// steps; it states the 2-Step Verification prerequisite and links
// myaccount.google.com/apppasswords as the place app passwords are created
// and managed. The steps below are written from those confirmed facts only
// — nothing here is invented UI copy that wasn't on the page.
internal val APP_PASSWORD_STEPS_GMAIL = listOf(
    "Turn on 2-Step Verification for your Google Account first — the app password option stays hidden until it's on.",
    "Go to myaccount.google.com/apppasswords (in a browser) and sign in.",
    "Create a new app password there — Google gives you a 16-character code.",
    "Paste that 16-character code into the \"App password\" field below (not your normal Google password).",
)

/** Builds the provider-specific question a user can copy into an AI
 * assistant or paste into a web search to get current, provider-specific
 * app-password steps. Deliberately takes only [providerKey]/[providerLabel]/
 * [host] — the email address and app password must NEVER be interpolated
 * into this string. It gets copied to the clipboard and/or opened in a
 * browser search, both of which are effectively public once triggered, so
 * leaking either credential here would be a real exposure, not a cosmetic
 * one. If you're editing this function to add more context, keep that
 * boundary — provider name and host only. */
internal fun buildAppPasswordPrompt(providerKey: String, providerLabel: String, host: String): String {
    val year = Calendar.getInstance().get(Calendar.YEAR)
    val providerPhrase = if (providerKey == "custom") {
        if (host.isNotBlank()) "my email provider at $host" else "my email provider"
    } else {
        providerLabel
    }
    return "How do I create an app password for $providerPhrase in $year to use with a third-party IMAP " +
        "email app? Tell me whether I need to turn on two-factor authentication first, the exact page or " +
        "menu path where I generate the app password, and the IMAP server name and port to use. Give me " +
        "the current steps and link the official help page."
}

/**
 * F-17: the web-search link for the same question. A custom host name is private to the user, so it is
 * never put in a search URL (the clipboard copy still names it). For a custom provider the search is
 * generic; a preset provider's name is public and stays.
 */
internal fun buildAppPasswordSearchUrl(providerKey: String, providerLabel: String, host: String): String {
    val searchHost = if (providerKey == "custom") "" else host
    val prompt = buildAppPasswordPrompt(providerKey, providerLabel, searchHost)
    return "https://www.google.com/search?q=" + URLEncoder.encode(prompt, "UTF-8")
}

/**
 * Everything this app knows about getting an app password out of one provider.
 *
 * Extracted so the two places that teach it -- the collapsed section on this
 * screen, and step 2 of the setup wizard, where the same material is the whole
 * point of the step -- cannot drift apart. It renders into whatever Column it
 * is placed in and owns no layout of its own beyond the spacing between its
 * own parts, so the wizard can put a button above it and this screen can put a
 * divider.
 *
 * Neither the email address nor the app password is a parameter, and that is
 * deliberate: the only string this builds for export is
 * [buildAppPasswordPrompt]'s, which goes to the clipboard and to a web search.
 */
@Composable
internal fun AppPasswordHelpBody(providerKey: String, providerLabel: String, host: String) {
    val context = LocalContext.current
    val helpUrl = APP_PASSWORD_HELP_URLS[providerKey]
    val helpText = APP_PASSWORD_HELP_TEXT[providerKey]
    // Flips to show inline confirmation after "Copy question" — kept minimal
    // per design note: Android 13+ already shows its own system confirmation
    // on clipboard writes, so this just needs to say what to do next (paste it
    // into an AI assistant), not duplicate "copied".
    var promptCopied by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (providerKey == "custom") {
            Text(
                "Turn on two-factor authentication in your email account first, then look " +
                    "for \"App passwords\" or \"App-specific passwords\" in its security settings.",
                style = MaterialTheme.typography.bodySmall,
            )
        } else if (helpText != null) {
            Text(helpText, style = MaterialTheme.typography.bodySmall)
        }

        // Inline numbered steps — only for Gmail, the one provider whose
        // official page was actually read and translated into steps here.
        // Every other provider relies on the help-page link and the prompt
        // buttons below instead of guessed steps.
        val inlineSteps = when (providerKey) {
            "gmail" -> APP_PASSWORD_STEPS_GMAIL
            else -> null
        }
        if (inlineSteps != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                inlineSteps.forEachIndexed { index, step ->
                    Text("${index + 1}. $step", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "Steps checked $APP_PASSWORD_STEPS_REVIEWED. If they don't match what you " +
                        "see, use the buttons below to get the current version.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Provider-specific gotchas that aren't obvious from the generic help
        // text above, surfaced only when they're relevant.
        if (providerKey == "icloud") {
            Text(
                "This must be an app-specific password generated at appleid.apple.com, not " +
                    "your main Apple ID password.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // A live-current fallback (and the primary path for providers with no
        // inline steps) that doesn't depend on any URL staying valid.
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = {
                    val prompt = buildAppPasswordPrompt(providerKey, providerLabel, host)
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("App password question", prompt))
                    promptCopied = true
                },
            ) { Text("Copy question") }
            TextButton(
                onClick = {
                    openUrl(context, buildAppPasswordSearchUrl(providerKey, providerLabel, host))
                },
            ) { Text("Search for steps") }
        }
        if (promptCopied) {
            Text(
                "Copied — paste it into Gemini, ChatGPT, or any AI assistant.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // Lower-emphasis third option: the static, pre-verified link. Precise
        // when current, but only as fresh as the last time someone re-verified
        // it — the two buttons above don't have that expiry problem.
        if (helpUrl != null) {
            TextButton(
                onClick = { openUrl(context, helpUrl) },
            ) { Text("Open $providerLabel's help page") }
        }
    }
}

@Composable
fun MailAccountScreen(
    onBack: () -> Unit,
    backLabel: String = "Settings",
    onTestConnection: ((String) -> Unit) -> Unit,
    imapProviders: List<ImapProviderInfo>,
    imapProvider: String,
    onImapProviderChange: (String) -> Unit,
    imapHost: String,
    onImapHostChange: (String) -> Unit,
    imapPort: Int,
    onImapPortChange: (Int) -> Unit,
    imapEmail: String,
    onImapEmailChange: (String) -> Unit,
    imapPasswordSaved: Boolean,
    savedImapEmail: String,
    onSaveImapSettings: (String, String, Int, String, String, (Boolean, String) -> Unit) -> Unit,
    onForgetImapPassword: () -> Unit,
    onRunWizard: () -> Unit,
) {
    val context = LocalContext.current
    // True if a saved password was found unreadable and thrown away since this
    // was last asked -- a Keystore key can go with a factory-reset-protection
    // event or a restore onto a new phone, and the app then simply asks for the
    // password again with nothing anywhere saying why. remember{} so the read
    // (which clears the flag) happens once per visit to this screen rather than
    // on every recomposition. This screen is the only reader: the caption has to
    // be consumed somewhere, and here it sits directly above the field it
    // explains.
    val passwordWasLost = remember { SecretStore.consumeSecretLost(context) }
    var testResult by remember { mutableStateOf<String?>(null) }
    // True from the moment the button is tapped until a result (success,
    // failure or timeout) arrives -- shown immediately rather than waiting
    // on the network, and also what disables the button so a second tap
    // cannot start a second check while one is already running.
    var testingConnection by remember { mutableStateOf(false) }
    var providerMenuOpen by remember { mutableStateOf(false) }
    // Password is deliberately never pre-filled from a saved value — Compose
    // state here is plain (unencrypted) memory, and re-displaying a saved
    // password back into a text field is exactly the kind of surfacing the
    // security spec for this feature rules out. An empty field with
    // imapPasswordSaved shown as a separate status line says the same thing
    // without ever redisplaying the secret. A blank field keeps the saved
    // password only for the same account: after a change of provider, server
    // or address the app asks for it again (decideSavePassword, SEC-29), and
    // the status line names the SAVED address, never the one being typed.
    var imapPasswordInput by remember { mutableStateOf("") }
    var imapPasswordVisible by remember { mutableStateOf(false) }
    var imapSaveBusy by remember { mutableStateOf(false) }
    var imapSaveStatus by remember { mutableStateOf<String?>(null) }
    val backendUsable = imapPasswordSaved
    // Collapsed by default. Expanded inline this runs to roughly a screen and a
    // half of text, and it used to sit between the password field and "Save &
    // connect" — so the one control every user needs was pushed off-screen by
    // help that most users need once, if ever.
    var helpExpanded by remember { mutableStateOf(false) }
    // "Touched" state so the required-field error only shows once the user
    // has actually visited and left the field blank, not on first render —
    // marking every required field as an error before the user has typed
    // anything would be hostile UX for a brand-new, empty screen.
    var emailTouched by remember { mutableStateOf(false) }
    var hostTouched by remember { mutableStateOf(false) }
    val emailIsError = emailTouched && imapEmail.isBlank()
    val hostIsError = imapProvider == "custom" && hostTouched && imapHost.isBlank()
    val saveEnabled = !imapSaveBusy && imapEmail.isNotBlank() && (imapProvider != "custom" || imapHost.isNotBlank())

    Scaffold(
        // Zero, deliberately: MainActivity's Scaffold has already padded
        // this NavHost for the status bar and the bottom bars, and insets
        // are not consumed by being turned into padding -- so a screen
        // Scaffold left on the default reserves the same strips a second
        // time. That silently cost about a row and a half of list height
        // on every screen, which is how two exports ended up below the
        // fold on the import picker.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatMailTopBar(
                title = "Mail account",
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
                .padding(14.dp)
                .fadingEdges(scrollState, MaterialTheme.colorScheme.background)
                .verticalScrollbar(scrollState)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // One instance per mailbox, stated first, above the backend picker,
            // because this screen is where a second instance gets pointed at a
            // mailbox the first one is already archiving into, which is the
            // exact moment the mistake is made. The record of what has been
            // sent lives in this instance's own sync_state.db, not in the
            // mailbox, so a second one starts from zero knowledge and re-files
            // every chat it is given. Nothing downstream can catch that: the
            // de-duplication is per-instance by construction, and the app can
            // add mail but never remove it.
            //
            // "Instance", not "device": two phones, or two installs on the same
            // phone, are the same failure.
            //
            // Weighting, decided deliberately: ONE quiet line in the same muted
            // caption style as every other note here -- no dialog, no banner, no
            // error colour, and not repeated on the sync screen. A caveat that
            // interrupts work it does not apply to gets dismissed unread. The
            // full explanation lives in Help and the user guide.
            Text(
                "One instance per mailbox. What has already been archived is " +
                    "remembered by this copy of the app, not by your mailbox, so any " +
                    "second instance using the same account — another phone, a PC, or " +
                    "a reinstall — will archive the same chats again, unless you carry " +
                    "that record across with Settings -> Backup & restore.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("Mail backend", style = MaterialTheme.typography.titleMedium)
            // A statement of fact, not a choice: there is one backend, and a
            // one-item dropdown is the worse lie -- it implies something else
            // is behind it. See docs/RESTORING-OAUTH.md if a second one ever
            // comes back.
            Text(BACKEND_LABELS[AppPrefs.MAIL_BACKEND_IMAP]!!)

            // The way back into the guided setup. The wizard runs by itself
            // the first time, but it is the only place that walks somebody
            // through getting an app password in order, so it has to stay
            // reachable afterwards -- switching provider, or a password the
            // provider has since revoked, puts an existing user back at
            // exactly the problem the wizard was written for.
            //
            // Offered here rather than replacing this screen: this form is
            // the faster path once you know what the fields are, and taking
            // it away to force everyone back through four steps would be the
            // wrong trade for the person who just needs to fix a typo.
            OutlinedButton(onClick = onRunWizard, modifier = Modifier.fillMaxWidth()) {
                Text("Set up again, step by step")
            }
            Box {
                OutlinedButton(onClick = { providerMenuOpen = true }) {
                    Text(imapProviders.firstOrNull { it.key == imapProvider }?.label ?: imapProvider)
                }
                DropdownMenu(expanded = providerMenuOpen, onDismissRequest = { providerMenuOpen = false }) {
                    imapProviders.forEach { info ->
                        val tier2Note = PROVIDER_TIER2_NOTE[info.key]
                        DropdownMenuItem(
                            text = { Text(info.label) },
                            // Batch 3b: same "should work, not tested yet"
                            // qualifier as the wizard's picker, so switching
                            // provider here carries the same honesty about
                            // what's proven versus what's expected to work.
                            trailingIcon = if (tier2Note != null) {
                                { Text(tier2Note, style = MaterialTheme.typography.labelSmall) }
                            } else null,
                            onClick = { onImapProviderChange(info.key); providerMenuOpen = false },
                        )
                    }
                }
            }
            // Only a custom server needs these typed in at all -- every known
            // provider's host/port is filled in and locked automatically, so
            // showing two disabled, pre-filled fields for Gmail/Yahoo/iCloud/
            // AOL/Fastmail was clutter with no decision behind it. The values
            // are still set (see MailAccountDraft.pickProvider) whether or not the
            // fields are on screen.
            if (showCustomServerFields(imapProvider)) {
                OutlinedTextField(
                    value = imapHost,
                    onValueChange = onImapHostChange,
                    label = { Text("Host *") },
                    isError = hostIsError,
                    supportingText = {
                        if (hostIsError) Text("Required")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { if (!it.isFocused) hostTouched = true },
                )
                OutlinedTextField(
                    value = imapPort.toString(),
                    onValueChange = { it.toIntOrNull()?.let(onImapPortChange) },
                    label = { Text("Port") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                value = imapEmail,
                onValueChange = onImapEmailChange,
                label = { Text("Email address *") },
                isError = emailIsError,
                supportingText = {
                    if (emailIsError) Text("Required")
                },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { if (!it.isFocused) emailTouched = true },
            )
            val imapPasswordHint = appPasswordHint(imapProvider, normalizeAppPassword(imapProvider, imapPasswordInput))
            OutlinedTextField(
                value = imapPasswordInput,
                onValueChange = { imapPasswordInput = it },
                label = { Text("App password") },
                visualTransformation = if (imapPasswordVisible) {
                    androidx.compose.ui.text.input.VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(
                        onClick = { imapPasswordVisible = !imapPasswordVisible },
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                contentDescription = if (imapPasswordVisible) "Hide password" else "Show password"
                            },
                    ) {
                        Text(if (imapPasswordVisible) "Hide" else "Show")
                    }
                },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
                supportingText = imapPasswordHint?.let { hint -> { Text(hint) } },
                modifier = Modifier.fillMaxWidth(),
            )

            val passwordStatus =
                if (imapPasswordSaved) "An app password is saved for $savedImapEmail." else "No app password saved yet."
            Text(
                passwordStatus,
                style = MaterialTheme.typography.bodySmall,
            )
            if (passwordWasLost && !imapPasswordSaved) {
                Text(
                    "Your saved app password could not be read on this device and " +
                        "has been cleared — this happens after a device reset or a " +
                        "restore onto a new phone. Nothing you have already synced " +
                        "is affected. Enter it once more to reconnect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                "Leave the password field blank to keep the currently saved password. " +
                    "If you change the provider, server or address, enter the app password again. " +
                    "The password is never shown or logged.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = saveEnabled,
                    onClick = {
                        imapSaveBusy = true
                        imapSaveStatus = null
                        onSaveImapSettings(imapProvider, imapHost, imapPort, imapEmail, imapPasswordInput) { success, message ->
                            imapSaveBusy = false
                            imapSaveStatus = message
                            if (success) imapPasswordInput = ""
                        }
                    },
                ) { Text(if (imapSaveBusy) "Connecting…" else "Save & connect") }
                if (imapPasswordSaved) {
                    TextButton(
                        onClick = onForgetImapPassword,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text("Forget saved password") }
                }
            }
            imapSaveStatus?.let { Text(it, modifier = Modifier.fillMaxWidth()) }

            // Contextual app-password help, keyed off the selected provider.
            // Deliberately placed *after* "Save & connect" and collapsed:
            // it is reference material for a once-per-account task, and
            // sitting above the button it pushed the only control that
            // matters off the bottom of the screen.
            //
            // Every static URL here was fetched and eyeballed as the
            // provider's own current "create an app password" page before
            // being hardcoded — this is the one place in this screen that
            // sends the user off-app, so it's worth the extra care.
            // Provider console menus drift over time though, which is why
            // this also offers a live "ask an AI / search" path rather than
            // relying solely on a static link.
            HorizontalDivider()
            val providerLabel = imapProviders.firstOrNull { it.key == imapProvider }?.label ?: imapProvider

            TextButton(onClick = { helpExpanded = !helpExpanded }) {
                Text(
                    if (helpExpanded) "Hide app password help"
                    else "Not sure how to get an app password?",
                )
            }

            if (helpExpanded) {
                AppPasswordHelpBody(
                    providerKey = imapProvider,
                    providerLabel = providerLabel,
                    host = imapHost,
                )
            }

            HorizontalDivider()

            // "Developer tools" heading dropped in the split — this button is
            // connection-diagnostic, not a dev-only affordance, so it now
            // reads as part of account/connection setup instead of being
            // filed under a heading that undersold its relevance to normal
            // users troubleshooting a failed save.
            Text("Connection", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(
                onClick = {
                    testingConnection = true
                    testResult = "Testing connection…"
                    onTestConnection { result ->
                        testingConnection = false
                        testResult = result
                    }
                },
                enabled = backendUsable && !testingConnection,
            ) {
                Text("Test connection")
            }
            // Directly under the button, always -- the same spot whether it
            // is the in-progress line or the final result.
            testResult?.let { Text(it, modifier = Modifier.fillMaxWidth()) }
        }
    }
}

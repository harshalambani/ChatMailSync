package com.chatmailsync.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * BUG-33: what is being typed on the Mail account screen, kept apart from the saved account that Home, Settings and the
 * wizard read. It starts from the saved values and is dropped when the screen is left; only a save (or the wizard, a
 * forget or a restore) changes the saved account, and the screen then starts again from those values.
 *
 * Plain values only: no Context and no AppPrefs, so it can be unit tested. The secret is never held here.
 */
internal class MailAccountDraft(provider: String, host: String, port: Int, email: String) {
    var imapProvider by mutableStateOf(provider)
    var imapHost by mutableStateOf(host)
    var imapPort by mutableStateOf(port)
    var imapEmail by mutableStateOf(email)

    /** A preset fills in its host and port; "custom" and a key no preset has leave them as they are. */
    fun pickProvider(key: String, presets: List<ImapProviderInfo>) {
        imapProvider = key
        if (key != "custom") {
            presets.firstOrNull { it.key == key }?.let {
                imapHost = it.host
                imapPort = it.port
            }
        }
    }
}

/**
 * BUG-33: the address Home shows as the account in use: the saved one, and only when the app can actually use the
 * account (a saved credential and a host). Otherwise null, and Home shows "Not connected / Set up".
 */
internal fun homeAccountLabelFor(backendReady: Boolean, email: String): String? = if (backendReady) email.ifBlank { null } else null

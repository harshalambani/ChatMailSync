package com.chatmailsync.app

/**
 * Strips all whitespace from a Gmail app password before it is used to
 * connect or saved (D2). Google shows an app password as four groups of
 * four letters with spaces between them ("abcd efgh ijkl mnop") so it is
 * easy to read on screen; pasting that exact text should work rather than
 * silently failing a login because of the spaces. No other provider is
 * touched here -- Yahoo and custom IMAP passwords come back exactly as
 * typed, because there is no confirmed provider convention of showing
 * spaces there, and silently rewriting a password the user typed on
 * purpose would be the wrong default.
 *
 * Deliberately a pure function of the already-typed value, not something
 * that rewrites the field as the user types: it runs once, at the moment
 * the password is used to test a connection or saved, so what the user
 * sees in the field is always exactly what they typed.
 */
fun normalizeAppPassword(provider: String, raw: String): String =
    if (provider == "gmail") raw.filterNot { it.isWhitespace() } else raw

/**
 * A gentle, non-blocking hint shown under an app-password field when the
 * normalized password does not look like the shape Gmail, Yahoo and AOL
 * actually issue -- 16 letters, no digits or punctuation. Returns null when
 * the password looks right, when it is blank (nothing to judge yet), and
 * for any provider this app does not know a confirmed shape for (iCloud,
 * Fastmail, custom IMAP) -- a wrong guess there would be worse than no hint.
 * AOL is included alongside Yahoo because it runs on the same backend and
 * issues app passwords the same way (Batch 3b).
 *
 * This must never gate Save or Test connection: providers occasionally
 * issue a password in a different shape, and the hint is advisory only.
 * It also never includes [normalized] itself -- this is rendered as
 * supportingText directly under the field, and the one thing it must never
 * do is echo the secret back onto the screen.
 */
fun appPasswordHint(provider: String, normalized: String): String? {
    if (normalized.isBlank()) return null
    if (provider != "gmail" && provider != "yahoo" && provider != "aol") return null
    val looksRight = normalized.length == 16 && normalized.all { it.isLetter() }
    return if (looksRight) {
        null
    } else {
        "App passwords are usually 16 letters. Check you copied the whole thing."
    }
}

/** What "Save & connect" does with the password field. Never carries the saved password out on a refusal. */
internal sealed interface SavePasswordDecision {
    /** Connect and, on success, save with [password] (typed, or the saved one for the same account). */
    data class Use(val password: String) : SavePasswordDecision {
        /** The generated text form would print the password; this one never does. */
        override fun toString() = "Use(password not shown)"
    }

    /** Do not connect and write nothing; show [message]. */
    data class Refuse(val message: String) : SavePasswordDecision
}

internal const val MESSAGE_ENTER_PASSWORD = "Enter the app password to connect with."
internal const val MESSAGE_ENTER_PASSWORD_AGAIN =
    "You changed the provider, server or address. Enter the app password for this account to connect."

/**
 * SEC-29: decides which password "Save & connect" on the Mail account screen may use. A typed password
 * is used as typed (after [normalizeAppPassword]), whether or not the account changed. A blank field
 * (only spaces counts as blank, for every provider) means "use the saved one", but only for the same
 * account: when the provider, server or address differs from the SAVED one, the saved password is not
 * used and the user is asked again. The comparison is [restoreChangesAccount], the same rule that
 * drops the saved password when a restore changes the account, so the Mail account screen and a
 * restore agree on what "another account" is. [savedProvider], [savedEmail] and [savedHost] are the
 * values saved in the preferences, never the ones being typed.
 */
internal fun decideSavePassword(
    provider: String,
    typedPassword: String,
    savedPassword: String?,
    savedProvider: String,
    savedEmail: String,
    savedHost: String,
    email: String,
    effectiveHost: String,
): SavePasswordDecision {
    val typed = normalizeAppPassword(provider, typedPassword)
    if (typed.isNotBlank()) return SavePasswordDecision.Use(typed)
    if (savedPassword.isNullOrBlank()) return SavePasswordDecision.Refuse(MESSAGE_ENTER_PASSWORD)
    if (restoreChangesAccount(savedProvider, savedEmail, savedHost, provider, email, effectiveHost)) {
        return SavePasswordDecision.Refuse(MESSAGE_ENTER_PASSWORD_AGAIN)
    }
    return SavePasswordDecision.Use(savedPassword)
}

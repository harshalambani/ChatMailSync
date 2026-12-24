package com.chatmailsync.core.mail

import java.time.LocalDateTime

/**
 * SEC-30: what the app trusts about a message time (or a run's last time) it reads back from its own
 * database or from a backup, which is a file the user can edit. A usable time is text, in the format
 * the app itself writes ("yyyy-MM-ddTHH:mm:ss", see ParsedMessage.timestampIso), and a real date.
 * Nothing here reads or returns message text.
 */
internal object StoredTime {
    /** A time more than this many days ahead of the phone's clock is not believed as a mark. */
    const val FUTURE_LIMIT_DAYS = 2L

    private val SHAPE = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}$")

    /** The time as a date, or null when [value] is not text, not in the app's format, or not a real date. */
    fun parse(value: Any?): LocalDateTime? {
        val text = value as? String ?: return null
        if (!SHAPE.matches(text)) return null
        return try {
            LocalDateTime.parse(text)
        } catch (_: Exception) {
            null
        }
    }

    fun isUsable(value: Any?): Boolean = parse(value) != null

    /** True when [value] is usable and lies more than [FUTURE_LIMIT_DAYS] days ahead of [now]. */
    fun isTooFarAhead(value: Any?, now: LocalDateTime): Boolean {
        val t = parse(value) ?: return false
        return t.isAfter(now.plusDays(FUTURE_LIMIT_DAYS))
    }

    /** Usable and not too far ahead: a time that may become a dedup mark. */
    fun isTrustedMark(value: Any?, now: LocalDateTime): Boolean = isUsable(value) && !isTooFarAhead(value, now)
}

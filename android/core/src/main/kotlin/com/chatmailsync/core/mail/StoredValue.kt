package com.chatmailsync.core.mail

import java.time.LocalDateTime

/**
 * SEC-33: what the app trusts about the other values it reads back from its own database or from a backup
 * (a file the user can edit, or that can be damaged), next to [StoredTime] for the times. A value of the wrong
 * kind (empty, a missing value, bytes, text in a number column) is turned into a harmless stand-in here, in one
 * place, so that no screen and no sync stops on it. A good backup never holds such a value, so nothing here
 * changes anything for a good one. Nothing here reads or returns message text.
 */
internal object StoredValue {
    /** What a start time that is not usable becomes: older than the numbering of copies, so no message is sent twice. */
    const val UNKNOWN_START = "1970-01-01T00:00:00"

    /** An id (chat id, fingerprint, key): text that is not empty, else null. */
    fun id(value: Any?): String? = (value as? String)?.takeIf { it.isNotEmpty() }

    /** A count: a whole number from 0 to [Int.MAX_VALUE], else 0. Text in a number column is not read. */
    fun count(value: Any?): Long {
        if (value !is Long && value !is Int && value !is Short && value !is Byte) return 0L
        val n = (value as Number).toLong()
        return if (n in 0L..Int.MAX_VALUE.toLong()) n else 0L
    }

    /** True when [value] is a whole number from 0 to [Int.MAX_VALUE] (as [count] reads it). */
    fun isCount(value: Any?): Boolean = (value is Long || value is Int || value is Short || value is Byte) &&
        (value as Number).toLong() in 0L..Int.MAX_VALUE.toLong()

    /** Text that is not empty, else null. */
    fun text(value: Any?): String? = (value as? String)?.takeIf { it.isNotEmpty() }

    /** Text that is not blank, else null. */
    fun nonBlank(value: Any?): String? = (value as? String)?.takeIf { it.isNotBlank() }

    /** One plain file name: not empty, not "." or "..", no "/", no "\", no control character; else null. */
    fun fileName(value: Any?): String? {
        val name = value as? String ?: return null
        if (name.isEmpty() || name == "." || name == "..") return null
        if (name.any { it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7F }) return null
        return name
    }

    /**
     * A run's start time: the value when its first 19 characters are a usable time that is not more than
     * [StoredTime.FUTURE_LIMIT_DAYS] days ahead of [now], else [UNKNOWN_START].
     */
    fun startedAt(value: Any?, now: LocalDateTime): String {
        val text = value as? String ?: return UNKNOWN_START
        if (text.length < 19) return UNKNOWN_START
        val head = text.substring(0, 19)
        return if (StoredTime.isTrustedMark(head, now)) text else UNKNOWN_START
    }

    /** A run's end time: usable and not too far ahead by the same 19-character rule, else null. */
    fun completedAt(value: Any?, now: LocalDateTime): String? {
        val text = value as? String ?: return null
        if (text.length < 19) return null
        return if (StoredTime.isTrustedMark(text.substring(0, 19), now)) text else null
    }
}

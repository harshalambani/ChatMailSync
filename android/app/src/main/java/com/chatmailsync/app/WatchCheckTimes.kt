package com.chatmailsync.app

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * UX-17: the wording for "when does the folder check run next" and "when did it last run". Pure
 * functions: the screen and the worker only feed them clocks and WorkManager's answer. Android can
 * run a periodic job late (Doze, battery saver), so nothing here promises an exact time: the next
 * check is always "around", and a time already in the past reads "due now", never an old clock time.
 */

/** WorkManager's "no next time" answer for work that is not scheduled. */
internal const val NO_NEXT_SCHEDULE = Long.MAX_VALUE

/** The next check's time, or null when there is nothing honest to show: only periodic work that is
 * waiting (ENQUEUED) or running has a next time, and WorkManager says Long.MAX_VALUE for none. */
internal fun nextCheckMillisOrNull(enqueuedOrRunning: Boolean, nextScheduleMillis: Long): Long? =
    if (!enqueuedOrRunning || nextScheduleMillis == NO_NEXT_SCHEDULE || nextScheduleMillis <= 0L) {
        null
    } else {
        nextScheduleMillis
    }

/** "14:30", "14:30 tomorrow", "14:30 yesterday", "14:30 today" or "13 Dec 14:30" in the given zone. */
internal fun approxTimeText(
    atMillis: Long,
    nowMillis: Long,
    zone: TimeZone,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault(),
    todayWord: String = "",
): String {
    val at = Calendar.getInstance(zone, locale).apply { timeInMillis = atMillis }
    val now = Calendar.getInstance(zone, locale).apply { timeInMillis = nowMillis }
    val clock = String.format(
        locale,
        if (is24Hour) "%02d:%02d" else "%d:%02d %s",
        *if (is24Hour) {
            arrayOf<Any>(at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE))
        } else {
            val h = at.get(Calendar.HOUR).let { if (it == 0) 12 else it }
            arrayOf<Any>(h, at.get(Calendar.MINUTE), if (at.get(Calendar.AM_PM) == Calendar.AM) "am" else "pm")
        },
    )
    val dayDiff = dayNumber(at) - dayNumber(now)
    return when (dayDiff) {
        0 -> if (todayWord.isEmpty()) clock else "$clock $todayWord"
        1 -> "$clock tomorrow"
        -1 -> "$clock yesterday"
        else -> {
            val month = java.text.DateFormatSymbols(locale).shortMonths[at.get(Calendar.MONTH)]
            "${at.get(Calendar.DAY_OF_MONTH)} $month $clock"
        }
    }
}

private fun dayNumber(c: Calendar): Int = c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR)

/** The "Check interval" row's subtitle. [intervalLabel] is the usual label, for example "Once a day". */
internal fun checkIntervalSubtitle(
    intervalLabel: String,
    hasFolder: Boolean,
    autoWatchOn: Boolean,
    nextMillis: Long?,
    nowMillis: Long,
    timeText: (Long) -> String,
): String = when {
    !hasFolder -> intervalLabel
    !autoWatchOn -> "$intervalLabel - automatic checks are off"
    nextMillis == null -> intervalLabel
    nextMillis <= nowMillis -> "$intervalLabel - next check due now"
    else -> "$intervalLabel - next check around ${timeText(nextMillis)}"
}

/** The second line under the interval: when the check last ran. Null until it has ever run. */
internal fun lastCheckedLine(
    hasFolder: Boolean,
    lastCheckedAt: Long,
    timeText: (Long) -> String,
): String? = if (!hasFolder || lastCheckedAt <= 0L) null else "Last checked ${timeText(lastCheckedAt)}"

/** What to store as the last-checked time after a run. A run that got past "no folder set" counts,
 * including one that found the folder lost; a run with no folder set leaves it alone. */
internal fun lastCheckedAfterRun(folderWasSet: Boolean, nowMillis: Long, previous: Long): Long =
    if (folderWasSet) nowMillis else previous

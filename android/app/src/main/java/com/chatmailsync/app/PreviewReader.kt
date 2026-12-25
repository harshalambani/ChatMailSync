package com.chatmailsync.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** BUG-39: reads the preview text of one queued export, by its file name. Blocking; the reader runs it off the main thread. */
typealias PreviewRead = (String) -> String

/** BUG-39: the one reading lane of the whole app. One value, not one per reader: a reading cannot be broken off. */
private val previewLane: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

/** What the preview card shows: the file it was opened for, and its text, or null while the file is still being read. */
class PreviewCard(val name: String, val text: String?) {
    val reading: Boolean get() = text == null
}

/**
 * BUG-39: the preview card of the home and queue screens. Reading a large export takes seconds, so it never happens on the
 * thread that draws the screen: [open] shows the card at once ("still reading") and returns; the text arrives later.
 *
 * The latest tap wins. [dispatcher] has one lane, and the default lane ([previewLane]) is shared by every reader in the app, so
 * two files are never read at the same time (memory), also after the screen was left or the phone was turned. A reading that has not
 * started yet is cancelled by the next tap; one that is under way cannot be broken off, so the next one waits for it and the
 * result of the first is dropped. [close], [filesChanged] and a cancelled [scope] also drop a result that is still to come.
 */
class PreviewReader(
    private val scope: CoroutineScope,
    private val read: PreviewRead,
    private val dispatcher: CoroutineDispatcher = previewLane,
) {
    /** The card to show, or null for none. */
    var card: PreviewCard? by mutableStateOf(null)
        private set

    private val lock = Any()
    private var generation = 0
    private var job: Job? = null

    /** Shows the card for [name] in its reading state and starts the reading. Returns at once. */
    fun open(name: String) {
        synchronized(lock) {
            val mine = ++generation
            job?.cancel()
            card = PreviewCard(name, null)
            job = scope.launch(dispatcher) {
                val text = try {
                    read(name)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // No file name, path or exception text: this line is all the card gets.
                    UNREADABLE
                }
                synchronized(lock) {
                    if (mine == generation && isActive) card = PreviewCard(name, text)
                }
            }
        }
    }

    /** Takes the card away; a reading under way finishes, but its result is dropped. */
    fun close() {
        synchronized(lock) {
            generation++
            job?.cancel()
            job = null
            card = null
        }
    }

    /** Takes the card away when its file is no longer in the queue. */
    fun filesChanged(names: Collection<String>) {
        val shown = card ?: return
        if (shown.name !in names) close()
    }

    companion object {
        /** The words CoreApi.formatPreview already uses for a file it cannot read. */
        const val UNREADABLE = "This file could not be read."
        const val READING = "Reading the export\u2026"
    }
}

/**
 * BUG-39: the one place the app asks the core for a preview text of a queued file. Called on the reader's background thread:
 * CoreHolder.get is synchronized, CoreApi.ready() is under its own lock, and AppPrefs reads SharedPreferences, which is thread-safe.
 */
fun previewReadFor(context: Context): PreviewRead = { name ->
    val path = ChatMailApplication.inboxDir(context).resolve(name).absolutePath
    ChatMailApplication.core(context).previewText(path, AppPrefs.getCutoffDate(context))
}

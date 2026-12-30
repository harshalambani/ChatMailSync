package com.chatmailsync.core.mail

/*
 * BUG-46: messages filed under the wording of a version that did not know WhatsApp's words in their language.
 *
 * Version 3.0.10 filed a photo of such an export as the text "IMG-1.jpg (...)", a left-out photo as the line
 * WhatsApp wrote, and a deleted message as a message. Reading the words changes those texts, and so their
 * fingerprints. Here the old fingerprints are looked up: a message that has its old row counts as filed, so nothing
 * goes out a second time without a yes. An attached photo or file with such a row is HELD: it is in the mailbox
 * without its file, and only an "add" answer files it again, this time with the file. A left-out photo with a
 * caption whose only row is the bare left-out line is held too: that row is its record, and its caption was never
 * filed (the export it came from was made without media). When gaps are not looked for (SyncManager.detectGaps
 * off), there is no question and a held message is simply not sent.
 *
 * Nothing is rewritten in the database: this is worked out from the rows at every sync.
 */

/**
 * The wordings 3.0.10 may have filed [m] under, each with the copy number it counted; empty when there is none.
 * The bare left-out line comes last, and only with [withBare].
 */
internal fun oldWordingsOf(m: ParsedMessage, withBare: Boolean = true): List<Pair<String, Int>> {
    val old = m.old
    val body = old.body ?: return emptyList()
    val out = ArrayList<Pair<String, Int>>(3)
    out.add(body to old.occurrence)
    old.leftOut?.let { out.add(it to old.leftOutOccurrence) }
    if (withBare) old.bare?.let { out.add(it to old.bareOccurrence) }
    return out
}

internal class OldWordingResult(
    private val filed: BooleanArray,
    private val held: BooleanArray,
    /** Every old-wording row found, also of a message that is filed under its own fingerprint as well. */
    val rows: Set<String>,
    /** How many dropped notes of each time have their old row. */
    private val noteTimesFound: Map<String, Int>,
) {
    val hasRows: Boolean get() = rows.isNotEmpty()

    val hasHeld: Boolean = held.any { it }

    fun isFiled(i: Int): Boolean = i < filed.size && filed[i]

    fun isHeld(i: Int): Boolean = i < held.size && held[i]

    /** [noteTimes] without one time for each note whose old row was found: that note's row is accounted for. */
    fun noteTimesLeft(noteTimes: List<String>): List<String> {
        if (noteTimesFound.isEmpty()) return noteTimes
        val used = HashMap(noteTimesFound)
        return noteTimes.filter { t ->
            val n = used[t] ?: 0
            if (n > 0) used[t] = n - 1
            n == 0
        }
    }

    /**
     * True for a message that must not go out: one filed under its old wording, and a held one unless the user
     * answered "add" for its own fingerprint. Null when there is none.
     */
    fun asPredicate(messages: List<ParsedMessage>, approved: Set<String>): ((ParsedMessage) -> Boolean)? {
        val out = java.util.IdentityHashMap<ParsedMessage, Boolean>()
        for (i in messages.indices) {
            val m = messages[i]
            val heldBack = isHeld(i) && computeMessageHash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence) !in approved
            if (isFiled(i) || heldBack) out[m] = true
        }
        if (out.isEmpty()) return null
        return { m -> out.containsKey(m) }
    }

    companion object {
        val EMPTY = OldWordingResult(BooleanArray(0), BooleanArray(0), emptySet(), emptyMap())
    }
}

/** [findOldWordingMessages] on the archive as it is now. Nothing is read when the export has no old wording. */
internal fun oldWordingOf(
    repo: StateRepository,
    chatId: String,
    messages: List<ParsedMessage>,
    notes: List<DroppedNote>,
    misread: MisreadResult,
    knownRows: List<StateRepository.ArchivedRow>? = null,
): OldWordingResult {
    if (chatId == LEGACY_CHAT_ID || (notes.isEmpty() && messages.none { it.old.body != null })) return OldWordingResult.EMPTY
    val rows = knownRows ?: repo.archivedRows(chatId)
    if (rows.isEmpty()) return OldWordingResult.EMPTY
    val labels = (repo.listChatSenders(chatId).map { it.sender } + messages.map { it.sender }).distinct()
    return findOldWordingMessages(chatId, messages, notes, rows, misread, labels)
}

/**
 * Which messages of [messages] and dropped notes of [notes] have a row in [rows] under their old wording. Rows of
 * [misread] are taken already, and no row serves two messages. A message is looked for under its own sender first,
 * then, for what is left, under the chat's other names ([labels]): the person may have been renamed since.
 */
internal fun findOldWordingMessages(
    chatId: String,
    messages: List<ParsedMessage>,
    notes: List<DroppedNote>,
    rows: List<StateRepository.ArchivedRow>,
    misread: MisreadResult,
    labels: Collection<String>,
): OldWordingResult {
    val n = messages.size
    val hasher = FastHasher()
    val byHash = HashMap<String, StateRepository.ArchivedRow>(rows.size * 2)
    val rowTimes = HashSet<String>(rows.size * 2)
    for (r in rows) {
        byHash[r.hash] = r
        rowTimes.add(r.ts)
    }
    val taken = HashSet<String>()
    for (i in 0 until n) if (misread.isMisread(i)) misread.rowOf(i)?.let { taken.add(it) }

    val found = HashSet<String>()
    val filed = BooleanArray(n)
    val held = BooleanArray(n)

    // A row from before copies were numbered stands for every copy of its text.
    fun claim(ts: String, sender: String, body: String, occurrence: Int): Boolean {
        var h = hasher.hash(chatId, ts, sender, body, occurrence)
        if (h !in byHash || h in taken) {
            if (occurrence < 2) return false
            h = hasher.hash(chatId, ts, sender, body, 1)
            if (byHash[h]?.legacy != true) return false
        }
        taken.add(h)
        found.add(h)
        return true
    }

    fun ownFiled(m: ParsedMessage): Boolean {
        if (hasher.hash(chatId, m.timestampIso, m.sender, m.body, m.occurrence) in byHash) return true
        return m.occurrence >= 2 && byHash[hasher.hash(chatId, m.timestampIso, m.sender, m.body, 1)]?.legacy == true
    }

    /** Whether the message's own wording (not the bare line) has a row, and whether its bare line has one. */
    val exact = BooleanArray(n)
    val bareFound = BooleanArray(n)

    // Every wording is claimed, so that no row of this message is left over.
    fun lookExact(i: Int, sender: String): Boolean {
        val m = messages[i]
        for ((body, occurrence) in oldWordingsOf(m, withBare = false)) if (claim(m.timestampIso, sender, body, occurrence)) exact[i] = true
        return exact[i]
    }

    fun lookBare(i: Int, sender: String, ts: String = messages[i].timestampIso): Boolean {
        val old = messages[i].old
        val bare = old.bare ?: return false
        if (claim(ts, sender, bare, old.bareOccurrence)) bareFound[i] = true
        return bareFound[i]
    }

    // [look] under the message's own sender, then, for what is left, under the chat's other names.
    fun search(which: List<Int>, look: (Int, String) -> Boolean) {
        val unfound = which.filterNot { look(it, messages[it].sender) }
        for (i in unfound) {
            val m = messages[i]
            if (m.timestampIso !in rowTimes) continue
            for (label in labels) if (label != m.sender && look(i, label)) break
        }
    }

    val old = (0 until n).filter { messages[it].old.body != null && !misread.isMisread(it) }
    val own = old.filter { ownFiled(messages[it]) }.toHashSet()
    // 1. The wording with everything in it, which says the most.
    search(old) { i, sender -> lookExact(i, sender) }
    // 2. The bare line, for a message nothing else accounts for.
    val bareOnly = old.filter { it !in own && !exact[it] }
    search(bareOnly) { i, sender -> lookBare(i, sender) }

    // 3. Dropped notes. Copies of one left-out line are alike, so a note takes any of them that is still free.
    fun claimNote(note: DroppedNote, ts: String, sender: String): Boolean = (1..note.occurrence).any { claim(ts, sender, note.body, it) }

    val noteTimesFound = HashMap<String, Int>()
    val unfoundNotes = notes.filterNot { claimNote(it, it.timestampIso, it.sender) }
    for (note in notes) if (note !in unfoundNotes) noteTimesFound.merge(note.timestampIso, 1, Int::plus)
    for (note in unfoundNotes) {
        var hit = note.timestampIso in rowTimes &&
            labels.any { it != note.sender && claimNote(note, note.timestampIso, it) }
        // BUG-35: in a chat filed with day and month exchanged, the note's row is under the exchanged time.
        if (!hit && misread.count > 0) {
            val swapped = exchangedDayAndMonth(java.time.LocalDateTime.parse(note.timestampIso))
            hit = swapped != null && claimNote(note, storedTimeText(swapped), note.sender)
        }
        if (hit) noteTimesFound.merge(note.timestampIso, 1, Int::plus)
    }

    // 4. The bare line of a message that is accounted for already: a row of an earlier export without media.
    search(old.filter { !bareFound[it] && (it in own || exact[it]) }) { i, sender -> lookBare(i, sender) }

    // BUG-35: a caption whose bare line was filed with day and month exchanged. An attached file is BUG-35's own.
    if (misread.count > 0) {
        for (i in bareOnly) {
            if (bareFound[i] || messages[i].attachmentFilename != null) continue
            val swapped = exchangedDayAndMonth(messages[i].timestamp) ?: continue
            lookBare(i, messages[i].sender, storedTimeText(swapped))
        }
    }

    for (i in old) {
        if (i in own || !(exact[i] || bareFound[i])) continue
        // Held: a photo or file without its file, and a caption of which only the left-out line was filed.
        if (messages[i].attachmentFilename != null || !exact[i]) held[i] = true else filed[i] = true
    }

    return if (found.isEmpty()) OldWordingResult.EMPTY else OldWordingResult(filed, held, found, noteTimesFound)
}

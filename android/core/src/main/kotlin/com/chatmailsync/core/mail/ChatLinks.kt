package com.chatmailsync.core.mail

import java.io.File

/**
 * BUG-05 / BUG-06: a chat's identity is the name in its export's file name, and that name is
 * inside every message fingerprint. When the name changes (number -> saved name, a renamed
 * contact or group) the export looks like a brand new chat. This file finds the probable
 * rename from what the phone already stores and applies it once the user confirms.
 *
 * Privacy (D30): matching reads stored FINGERPRINTS only. The new export is hashed under each
 * candidate old chat id and the hashes are compared with the stored ones; no stored message
 * text exists or is read, and nothing here logs a name, a number or a message.
 */

/** The id the pre-2.10 app gave every export whose name had no ASCII letter or digit. */
const val LEGACY_CHAT_ID = "unknown_chat"

/**
 * Fewest identical archived messages that make a pair a probable rename. One shared message
 * could be a coincidence (a forwarded line); two with the same time, sender and text are not.
 */
const val MIN_LINK_MATCHES = 2

enum class LinkKind {
    /** The export is the same chat as [LinkProposal.oldChatId], under a new name. */
    RENAME,

    /** The export is one of the chats that used to share the legacy record. */
    LEGACY,
}

/** One question for the user: is [fileName] the chat already archived as [oldDisplayName]? */
data class LinkProposal(
    val newChatId: String,
    val newDisplayName: String,
    val oldChatId: String,
    val oldDisplayName: String,
    /** How many of the export's messages are already archived under the old chat. */
    val matched: Int,
    val kind: LinkKind,
    val fileName: String,
)

/**
 * Proposals for one export, best match first. Empty when the export is not a candidate: it already
 * belongs to a chat, it is already linked, or nothing archived matches it well enough. A pair the
 * user declined is never offered again.
 */
fun findLinkProposals(repo: StateRepository, file: File, info: ChatInfo): List<LinkProposal> {
    if (repo.isAlias(info.chatId) || repo.getChat(info.chatId) != null) return emptyList()
    val candidates = repo.listChats().filter {
        it.chatId != info.chatId && !repo.isAlias(it.chatId) && !repo.isLinkDeclined(info.chatId, it.chatId)
    }
    if (candidates.isEmpty()) return emptyList()

    val messages = readChat(file, info.chatId).messages
    if (messages.isEmpty()) return emptyList()

    val out = ArrayList<LinkProposal>()
    for (c in candidates) {
        val rows = repo.archivedRows(c.chatId)
        if (rows.isEmpty()) continue
        val found = archiveMatch(repo, c.chatId, messages, rows)
        // BUG-42: a greeting sent to several people is in all their chats, so two shared messages are enough only
        // for nearly the same name and for the shared legacy record.
        val twoAreEnough = c.chatId == LEGACY_CHAT_ID || nearlySameName(info.displayName, c.displayName)
        var matched = if (found.matched >= MIN_LINK_MATCHES && (twoAreEnough || found.isMostly())) found.matched else 0
        // BUG-35: no proposal as read now; try the export as an old version read it (day and month exchanged). Two
        // are enough there: this reading does not know renamed people, so a true match can be half only.
        if (matched == 0) matched = matchedExchanged(c.chatId, messages, rows).size
        if (matched >= MIN_LINK_MATCHES) {
            out.add(
                LinkProposal(
                    newChatId = info.chatId,
                    newDisplayName = info.displayName,
                    oldChatId = c.chatId,
                    oldDisplayName = c.displayName,
                    matched = matched,
                    kind = if (c.chatId == LEGACY_CHAT_ID) LinkKind.LEGACY else LinkKind.RENAME,
                    fileName = file.name,
                ),
            )
        }
    }
    return out.sortedWith(compareByDescending<LinkProposal> { it.matched }.thenBy { it.oldChatId })
}

/**
 * The export's messages whose fingerprint already exists in [oldChatId], keyed by that stored
 * fingerprint. A rename usually relabels the OTHER party too (a number becomes a saved name), so a
 * sender label the old chat never had is also tried as each old label the export no longer uses;
 * the best-matching old label wins, per new label. Only labels, times and fingerprints are read.
 */
internal fun matchedOldHashes(
    repo: StateRepository,
    oldChatId: String,
    messages: List<ParsedMessage>,
    stored: Set<String>,
): Map<String, Matched> {
    // The wording as read now first, then (BUG-46) those of an older version; one row per message.
    fun match(m: ParsedMessage, sender: String): Pair<String, Matched>? {
        val h = StateRepository.computeMessageHash(oldChatId, m.timestampIso, sender, m.body, m.occurrence)
        if (h in stored) return h to Matched(m, m.body, m.occurrence)
        for ((body, occurrence) in oldWordingsOf(m)) {
            val old = StateRepository.computeMessageHash(oldChatId, m.timestampIso, sender, body, occurrence)
            if (old in stored) return old to Matched(m, body, occurrence)
        }
        return null
    }
    val out = LinkedHashMap<String, Matched>()
    for (m in messages) match(m, m.sender)?.let { out.putIfAbsent(it.first, it.second) }
    val oldLabels = repo.listChatSenders(oldChatId).map { it.sender }.toSet()
    if (oldLabels.isEmpty()) return out
    val newLabels = messages.map { it.sender }.toSet()
    val fresh = newLabels - oldLabels
    val spare = oldLabels - newLabels
    for (label in fresh) {
        var best: Map<String, Matched> = emptyMap()
        for (old in spare) {
            val hits = LinkedHashMap<String, Matched>()
            for (m in messages) {
                if (m.sender != label) continue
                match(m, old)?.let { hits.putIfAbsent(it.first, it.second) }
            }
            if (hits.size > best.size) best = hits
        }
        for ((h, m) in best) out.putIfAbsent(h, m)
    }
    return out
}

/** A message of an export and the wording it was found under. */
internal class Matched(val message: ParsedMessage, val body: String, val occurrence: Int)

/** Every open question for the exports waiting in [inboxDir]. Read-only: nothing is written. */
fun scanLinkProposals(repo: StateRepository, inboxDir: File): List<LinkProposal> {
    val out = ArrayList<LinkProposal>()
    for (file in listInboxFiles(inboxDir)) {
        try {
            out.addAll(findLinkProposals(repo, file, chatInfoFor(repo, file)))
        } catch (_: Exception) {
            // An unreadable export is reported by the sync itself, not here.
        }
    }
    return out
}

/**
 * Applies a confirmed link. A RENAME adds the alias, so the export is read under the old chat's
 * id: its fingerprints equal the stored ones, and cutoff, thread and history carry on. A LEGACY
 * link splits the chat out of the shared record (see [StateRepository.adoptFromLegacy]).
 * Returns how many fingerprints were carried over (RENAME: the matched count).
 */
fun applyLink(repo: StateRepository, proposal: LinkProposal, file: File): Int {
    return when (proposal.kind) {
        LinkKind.RENAME -> {
            repo.addChatLink(proposal.newChatId, proposal.oldChatId)
            proposal.matched
        }
        LinkKind.LEGACY -> {
            val stored = repo.hashesForChat(proposal.oldChatId)
            val entries = ArrayList<StateRepository.AdoptEntry>()
            val seen = HashSet<String>()
            val parsed = readChat(file, proposal.newChatId).messages
            val matches = matchedOldHashes(repo, proposal.oldChatId, parsed, stored)
            for (m in parsed) {
                val (old, match) = matches.entries.firstOrNull { it.value.message === m } ?: continue
                if (!seen.add(old)) continue
                // BUG-46: the wording that matched, so a photo filed without its file is still asked about.
                val new = StateRepository.computeMessageHash(proposal.newChatId, m.timestampIso, m.sender, match.body, match.occurrence)
                entries.add(StateRepository.AdoptEntry(old, new, m.timestampIso))
            }
            repo.adoptFromLegacy(
                proposal.oldChatId, proposal.newChatId, proposal.newDisplayName, file.name, entries,
            )
        }
    }
}

/** Records "not the same chat": the pair is kept separate and never asked about again. */
fun declineLink(repo: StateRepository, proposal: LinkProposal) {
    repo.declineChatLink(proposal.newChatId, proposal.oldChatId)
}

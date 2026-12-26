"""The privacy policy is written twice, and unlike the FAQ's answers the words
themselves are a promise about what the software does with someone's messages.

* ``PrivacyScreen.kt`` is the copy the app carries.
* ``docs/privacy.html`` is the hosted page. It may carry links, ``<strong>`` and
  entities that have no equivalent in the app.

The two copies are compared **section by section, word for word**, after the
markup, entities, dashes, quotes, arrows, bullets and white space are normalised
away (``_normalise`` and ``_html_sections``). Nothing is excused by a list of
exceptions: if a section differs, the wording is made equal. The only text the
hosted page may add is the sentence about the former name in its "Last updated"
line.

A second guard (PRIV-08) reads every table the database creates and every key a
backup may carry, and requires the policy to name each one, so a new table or
setting cannot ship without the policy saying so.

Why this exists at all: Indus Appstore put the app on hold twice over the
privacy policy. The remedy was to stop linking to it and start carrying it.
Carrying it means two copies, and two copies drift.

Until 2.1.5 there was a third copy in the Windows desktop app (tag
``windows-final``), compared here character for character.
"""

from __future__ import annotations

import html
import re
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
PRIVACY_HTML = REPO / "docs" / "privacy.html"
PRIVACY_SCREEN = (
    REPO
    / "android"
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "chatmailsync"
    / "app"
    / "PrivacyScreen.kt"
)

# The policy has ten sections. Stated here as a floor rather than left implied,
# because every comparison below is between two parsed structures -- and two
# parsers that both silently return nothing would agree perfectly. A test that
# cannot fail is worse than no test, and this is the line that stops that.
EXPECTED_SECTIONS = 10


# ---------------------------------------------------------------------------
# Parsing
# ---------------------------------------------------------------------------


def _normalise(text: str) -> str:
    """Compare meaning, not typography.

    The hosted page is written with em-dashes and HTML entities; the app
    carries plain ASCII, because the Kotlin source is read by people in
    editors that do not all agree about encodings. None of that is drift.
    """
    text = html.unescape(text)
    for dash in ("—", "–"):
        text = text.replace(dash, "-")
    text = text.replace("\u00a0", " ").replace("•", " ")
    text = text.replace("→", "->")
    for quote in ("“", "”"):
        text = text.replace(quote, '"')
    for quote in ("‘", "’"):
        text = text.replace(quote, "'")
    return re.sub(r"\s+", " ", text).strip()


def _parse_kotlin() -> tuple[str, list[tuple[str, list[str]]]]:
    """Read PRIVACY_LAST_UPDATED and PRIVACY_POLICY out of the Kotlin source.

    Kotlin has no literal this can be handed to a parser, so the list is read
    the way it is written: a run of string literals, where the one followed by
    ``to listOf(`` is a heading, and a literal preceded by ``+`` continues the
    paragraph before it rather than starting a new one.
    """
    src = PRIVACY_SCREEN.read_text(encoding="utf-8")

    match = re.search(r'PRIVACY_LAST_UPDATED\s*=\s*\n?\s*"([^"]*)"', src)
    assert match, "PRIVACY_LAST_UPDATED not found in PrivacyScreen.kt"
    last_updated = match.group(1)

    body = src.split("internal val PRIVACY_POLICY", 1)[1].split("\n)\n", 1)[0]

    sections: list[tuple[str, list[str]]] = []
    current: tuple[str, list[str]] | None = None
    pending: str | None = None
    literal = re.compile(r'"((?:[^"\\]|\\.)*)"')

    index = 0
    while True:
        match = literal.search(body, index)
        if not match:
            break
        text = match.group(1).replace('\\"', '"').replace("\\\\", "\\")
        # Kotlin sources carry non-ASCII as \uXXXX escapes; compare what is rendered.
        text = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m.group(1), 16)), text)
        before = body[: match.start()].rstrip()
        after = body[match.end() :].lstrip()
        index = match.end()

        if after.startswith("to listOf("):
            if pending is not None and current is not None:
                current[1].append(pending)
            pending = None
            current = (text, [])
            sections.append(current)
        elif before.endswith("+"):
            pending = (pending or "") + text
        else:
            if pending is not None and current is not None:
                current[1].append(pending)
            pending = text

    if pending is not None and current is not None:
        current[1].append(pending)

    return last_updated, sections


def _parse_html() -> tuple[str, list[str]]:
    """Headings and the "Last updated" line from the hosted page."""
    src = PRIVACY_HTML.read_text(encoding="utf-8")
    headings = [
        _normalise(re.sub(r"<[^>]+>", "", h))
        for h in re.findall(r"<h2[^>]*>(.*?)</h2>", src, re.S)
    ]
    # Up to the closing tag, not to the first full stop -- the version number
    # in "version 2.0.0." is full of them.
    match = re.search(r"(Last updated:[^<]*)", src)
    assert match, "no 'Last updated' line in docs/privacy.html"
    return _normalise(re.sub(r"<[^>]+>", "", match.group(1))), headings


_BLOCK_TAGS = re.compile(r"</?(?:p|li|ul|ol|h2|div|br|footer)\b[^>]*>", re.I)


def _html_sections(src: str | None = None) -> list[tuple[str, str]]:
    """(heading, normalised body text) for each ``<h2>`` section of the hosted page.

    Block tags become a space, inline tags (``strong``, ``a``, ``code``) vanish,
    so ``(<code>EXAMINE</code>)`` reads ``(EXAMINE)`` as in the app. The footer
    ("Back to app overview") is outside the policy and is cut off.
    """
    if src is None:
        src = PRIVACY_HTML.read_text(encoding="utf-8")
    src = src.split("<footer>", 1)[0]
    parts = re.split(r"<h2[^>]*>(.*?)</h2>", src, flags=re.S)
    out = []
    for i in range(1, len(parts), 2):
        heading = _normalise(re.sub(r"<[^>]+>", "", parts[i]))
        body = _BLOCK_TAGS.sub(" ", parts[i + 1])
        body = re.sub(r"<[^>]+>", "", body)
        out.append((heading, _normalise(body)))
    return out


def _kotlin_sections() -> list[tuple[str, str]]:
    return [
        (_normalise(h), _normalise(" ".join(paras))) for h, paras in _parse_kotlin()[1]
    ]


# ---------------------------------------------------------------------------
# Tests
# ---------------------------------------------------------------------------


def test_parsers_actually_found_the_policy():
    """The guard the other tests rest on. See EXPECTED_SECTIONS above."""
    _, kotlin = _parse_kotlin()
    _, headings = _parse_html()

    assert len(kotlin) == EXPECTED_SECTIONS
    assert len(headings) == EXPECTED_SECTIONS
    assert all(paras for _, paras in kotlin), "a Kotlin section parsed with no text"


def test_hosted_page_carries_the_same_headings_in_the_same_order():
    _, kotlin = _parse_kotlin()
    _, headings = _parse_html()
    assert [_normalise(h) for h, _ in kotlin] == headings


def test_hosted_page_last_updated_starts_with_the_apps():
    kotlin_updated, _ = _parse_kotlin()
    html_updated, _ = _parse_html()

    # The hosted page carries the app's line and then one sentence more -- a
    # note that the app was previously called "WhatsApp Chat Sync to Gmail" --
    # which is there for someone arriving on an old link, and would be noise
    # inside an app that has only ever shown the current name. So: prefix,
    # not equality.
    assert html_updated.startswith(_normalise(kotlin_updated))
    # And the extra sentence is the only thing the page adds.
    assert "Previously published as" in html_updated[len(_normalise(kotlin_updated)) :]


def test_every_section_has_the_same_words_in_both_copies():
    """PRIV-08: the whole wording, not only the headings."""
    app = _kotlin_sections()
    page = _html_sections()
    assert len(app) == len(page) == EXPECTED_SECTIONS
    for (app_head, app_text), (page_head, page_text) in zip(app, page):
        assert app_head == page_head
        assert app_text, f"empty section: {app_head}"
        assert app_text == page_text, _first_difference(app_head, app_text, page_text)


def _first_difference(heading: str, app: str, page: str) -> str:
    n = next((i for i, (a, b) in enumerate(zip(app, page)) if a != b), min(len(app), len(page)))
    return (
        f"section {heading!r} differs at character {n}:\n"
        f"  app : ...{app[max(0, n - 40) : n + 80]}\n"
        f"  page: ...{page[max(0, n - 40) : n + 80]}"
    )


def test_the_section_comparison_can_fail():
    """The comparison above must catch one changed word, one added clause, one missing sentence."""
    base = "<h2>A</h2><p>The app keeps <strong>its</strong> copy until the sync is finished.</p>"
    same = _html_sections(base)
    assert same == [("A", "The app keeps its copy until the sync is finished.")]
    for changed in (
        base.replace("finished", "done"),
        base.replace("until the sync is finished", "until the sync is finished or stopped"),
        base.replace(" until the sync is finished", ""),
    ):
        assert _html_sections(changed) != same


def test_the_hosted_url_is_still_offered_as_a_secondary():
    """Carrying the policy did not mean dropping the link -- the app still
    points at the canonical copy, it just no longer depends on it."""
    kotlin_src = PRIVACY_SCREEN.read_text(encoding="utf-8")
    assert "PRIVACY_POLICY_URL" in kotlin_src


def test_no_unresolved_markup_leaked_into_the_app():
    """The app does not render HTML, so an entity or a tag that survived the
    move from the hosted page would be shown to the user literally."""
    for heading, paragraphs in _parse_kotlin()[1]:
        for text in [heading, *paragraphs]:
            assert "<" not in text, f"markup in app text: {text[:60]!r}"
            assert "&amp;" not in text and "&mdash;" not in text


# ---------------------------------------------------------------------------
# PRIV-02: the policy must describe what 2.9.0 really keeps
# ---------------------------------------------------------------------------


def _full_text(path_kind: str) -> str:
    """Every word of one copy of the policy, normalised, lower-cased."""
    if path_kind == "app":
        _, sections = _parse_kotlin()
        parts = [h + " " + " ".join(p) for h, p in sections]
    else:
        src = PRIVACY_HTML.read_text(encoding="utf-8")
        parts = [re.sub(r"<[^>]+>", " ", src)]
    return _normalise(" ".join(parts)).lower()


# Sentences that were true until the app started keeping more than a database
# (the export copy, the sender names, Android's own backup) and are false now.
# NEGATIVE test: they must be gone from BOTH copies, not merely joined by a
# new paragraph that contradicts them.
_RETIRED_SENTENCES = (
    "no message text and no attachments",
    "stays on your device unless you export a backup",
    "the only thing the app keeps",
    "a saved password does not travel",
    "windows dpapi",
)


def test_retired_sentences_are_gone_from_both_copies():
    for kind in ("app", "html"):
        text = _full_text(kind)
        for sentence in _RETIRED_SENTENCES:
            assert sentence not in text, f"{kind} copy still says: {sentence!r}"


def test_both_copies_state_what_this_version_keeps():
    required = (
        "if you have version 2.2.0 or earlier",
        "no time limit",
        "the first time a sync runs after you update",
        "names or phone numbers of the people who appear",
        "android's own backup",
        "the key that opens it never leaves the phone",
    )
    for kind in ("app", "html"):
        text = _full_text(kind)
        for phrase in required:
            assert phrase in text, f"{kind} copy is missing: {phrase!r}"


def test_the_retired_sentence_check_can_fail():
    """The guard above must not be a test that cannot fail."""
    assert "the only thing the app keeps" in _normalise(
        "The only thing the app keeps is a small database"
    ).lower()


def test_kotlin_source_is_ascii_and_escapes_decode_to_the_rendered_bullet():
    """Kotlin sources carry non-ASCII as escapes; the parser must decode them."""
    src = PRIVACY_SCREEN.read_text(encoding="utf-8")
    assert src.isascii(), "PrivacyScreen.kt has a literal non-ASCII character"
    bullets = [p for _, ps in _parse_kotlin()[1] for p in ps if p.startswith("\u2022 ")]
    assert len(bullets) >= 8


_RETIRED_2 = (
    "one promise",
    "like any other message",
    "deleting the app removes it",
    "never automatically",
)
_NEW_SENTENCES = (
    "uninstalling the app, or clearing its data, deletes this database from your phone. "
    "a copy already in android's own backup, or in a backup file you wrote, is not deleted by that.",
    "the app writes this file only when you ask it to, and only to the place you pick.",
)


def test_approved_wording_changes_are_in_both_copies():
    for kind in ("app", "html"):
        text = _full_text(kind)
        for phrase in _RETIRED_2:
            assert phrase not in text, f"{kind} copy still says: {phrase!r}"
        for sentence in _NEW_SENTENCES:
            assert sentence in text, f"{kind} copy is missing: {sentence!r}"
        assert "like any other mail" in text


# ---------------------------------------------------------------------------
# PRIV-08: the policy must say when an export stays, and list everything kept
# ---------------------------------------------------------------------------

ANDROID = REPO / "android"
README = REPO / "README.md"
USER_GUIDE = REPO / "docs" / "user-guide.md"
HELP_SCREEN = PRIVACY_SCREEN.parent / "HelpScreen.kt"


def _policy_text(kind: str) -> str:
    """One copy of the policy as normalised, lower-case words (inline tags removed)."""
    sections = _kotlin_sections() if kind == "app" else _html_sections()
    return " ".join(f"{h} {t}" for h, t in sections).lower()


def _flat(path: Path) -> str:
    """A file's words, lower-case, with Kotlin string joins and escapes undone, so a phrase
    that the source splits across literals ('" +\\n  "') is still found."""
    text = path.read_text(encoding="utf-8")
    text = re.sub(r'"\s*\+\s*\n\s*"', "", text)
    text = text.replace('\\"', '"')
    text = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m.group(1), 16)), text)
    return _normalise(text).lower().replace("**", "")


# Sentences that were true until 3.0.9 (an export could stay after its sync) or until the database
# grew its newer tables, and are not true now. NEGATIVE test: gone from every surface.
_RETIRED_POLICY_PHRASES = (
    "everything version 2.9.0 keeps",
    "the export you import, until its sync is finished.",
    "the app deletes that copy. if the sync fails, is stopped, or finds no messages",
    "used purely to avoid re-sending the same message",
    "it keeps your export file only until its sync is finished.",
    "only in a backup you export yourself",
    "theme, batch size, mail provider, port and email address",
    "settings -> forget saved password",
    "version 2.9.0 deletes those copies",
    "your theme and batch choices",
    "purely to avoid sending the same message twice",
    "it holds no permission to delete anything",
    "and no defect in it",
    "the app deletes that copy, with one exception",
)
_RETIRED_ELSEWHERE = {
    "README.md": ("no copy is kept", "stays in the inbox and is reported"),
    "docs/user-guide.md": (
        "queued copy of each export; your original",
        "then remove the kept file from the queue with its x and import a fresh export",
    ),
    "HelpScreen.kt": (
        "it keeps no second copy",
        "then remove the kept file from the queue with its x and import a fresh export",
    ),
}
_NEW_POLICY_PHRASES = (
    "with two exceptions. first, if the app has asked you \"add missing messages?\" about that chat, "
    "the copy stays until you have answered and a later sync of it completes",
    "second, if some messages in the export have a date or time the app cannot read, the copy is not "
    "deleted",
    "there is no time limit on that",
    "or if the app is waiting for your answer to \"is this the same chat?\"",
    "moves to a list called \"cannot be read\" and stays there until you remove it",
    "you can remove a waiting copy yourself at any time, on home or in the sync queue",
    "a list of your chats, if you export one",
    "\"export list as csv\" writes a file with each chat's id and name",
    "stays in its private cache until you export the list again, or until the cache is cleared",
    "and a list of your chats that you choose to export, it stays on your device",
    "version 2.9.0 and later delete those copies",
    "in a backup or a chat list you export yourself",
    "(settings, then mail account, then forget saved password)",
    "to carry each chat on where it left off without sending the same message twice",
    "none of the ten mail commands it uses can delete or change a message that is already in your mailbox",
    "if the app is closed in the middle of an import, the unfinished copy stays in its private storage "
    "until a later import clears it",
)


def test_retired_policy_sentences_are_gone_from_both_copies():
    for kind in ("app", "html"):
        text = _policy_text(kind)
        for phrase in _RETIRED_POLICY_PHRASES:
            assert phrase not in text, f"{kind} copy still says: {phrase!r}"


def test_retired_sentences_are_gone_from_the_readme_the_guide_and_help():
    paths = {"README.md": README, "docs/user-guide.md": USER_GUIDE, "HelpScreen.kt": HELP_SCREEN}
    for name, phrases in _RETIRED_ELSEWHERE.items():
        text = _flat(paths[name])
        for phrase in phrases:
            assert phrase not in text, f"{name} still says: {phrase!r}"


def test_both_copies_say_when_an_export_stays_and_what_else_is_kept():
    for kind in ("app", "html"):
        text = _policy_text(kind)
        for phrase in _NEW_POLICY_PHRASES:
            assert phrase in text, f"{kind} copy is missing: {phrase!r}"


def test_readme_guide_and_help_give_the_exception():
    for path in (README, USER_GUIDE, HELP_SCREEN):
        text = _flat(path)
        assert "add missing messages?" in text and "a later sync completes" in text, path.name
        assert "cannot be read" in text, path.name


def test_the_old_phrases_check_can_fail():
    """The negative tests above must be able to fail."""
    old = "The export you import, until its sync is finished. The app holds its own copy."
    assert "the export you import, until its sync is finished." in _normalise(old).lower()


# --- the guard against the next drift ---------------------------------------------------------

# Every table the database creates, and the words of the policy that cover it. The words must be
# in BOTH copies. A table or a backup setting that is not here fails the test below.
TABLE_PHRASES = {
    "chats": "the names of the chats you have synced",
    "sync_runs": "the history of sync runs",
    "message_hashes": "a one-way hash and the message's time",
    "chat_cutoffs": "any cutoff date set for a chat",
    "chat_senders": "the names or phone numbers of the people who appear in it",
    "app_state": "which name is your own",
    "chat_links": "which chats are the same or are not",
    "link_declines": "which chats are the same or are not",
    "pending_uploads": "that email's message-id",
    "pending_messages": "a one-way hash of each message in it",
    "gap_answers": "a one-way hash of each older message you chose to add or to skip",
    "imported_bundles": "which backup files were restored on this phone",
}
SETTING_PHRASES = {
    "chunk_size": "batch size",
    "watch_interval_minutes": "how often the watched folder is checked",
    "synced_file_policy": "what happens to a file after import",
    "theme_mode": "theme, batch size",
    "dry_run_default": "the test-run switch",
    "mail_backend": "the connection type",
    "imap_provider": "mail provider",
    "imap_port": "mail provider, port and email address",
    "imap_email": "port and email address",
}
_UPDATE_HINT = (
    "update the policy (docs/privacy.html and PrivacyScreen.kt, the same words) and add the "
    "phrase to {where} in tests/test_privacy_parity.py"
)
_CREATE_TABLE = re.compile(r"CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?([A-Za-z_][A-Za-z0-9_]*)", re.I)
_PORTABLE = re.compile(r"val\s+PORTABLE_SETTINGS\b[^=]*=\s*setOf\(([^)]*)\)", re.S)


def _tables_in(source: str) -> set[str]:
    return set(_CREATE_TABLE.findall(source))


def _settings_in(source: str) -> set[str]:
    match = _PORTABLE.search(source)
    return set(re.findall(r'"([^"]+)"', match.group(1))) if match else set()


def _kotlin_main_sources() -> list[str]:
    files = sorted(ANDROID.glob("*/src/main/**/*.kt"))
    return [f.read_text(encoding="utf-8") for f in files]


def _uncovered(found: set[str], phrases: dict[str, str], what: str, where: str) -> list[str]:
    return [
        f"{what} {name!r} is not covered by the privacy policy: " + _UPDATE_HINT.format(where=where)
        for name in sorted(found - set(phrases))
    ]


def _missing_phrases(phrases: dict[str, str], app_text: str, page_text: str) -> list[str]:
    out = []
    for name, phrase in sorted(phrases.items()):
        for label, text in (("PrivacyScreen.kt", app_text), ("docs/privacy.html", page_text)):
            if phrase not in text:
                out.append(f"{label} does not say {phrase!r} (covers {name!r})")
    return out


def test_the_source_scan_found_tables_and_settings():
    """A scan that finds nothing would let every other check pass on nothing."""
    sources = _kotlin_main_sources()
    tables = set().union(*(_tables_in(s) for s in sources)) if sources else set()
    settings = set().union(*(_settings_in(s) for s in sources)) if sources else set()
    assert len(tables) >= 12, f"found only {sorted(tables)}"
    assert len(settings) >= 9, f"found only {sorted(settings)}"


def test_every_table_and_backup_setting_is_covered_by_the_policy():
    sources = _kotlin_main_sources()
    tables = set().union(*(_tables_in(s) for s in sources))
    settings = set().union(*(_settings_in(s) for s in sources))
    problems = _uncovered(tables, TABLE_PHRASES, "database table", "TABLE_PHRASES")
    problems += _uncovered(settings, SETTING_PHRASES, "backup setting", "SETTING_PHRASES")
    problems += _missing_phrases(
        {**TABLE_PHRASES, **SETTING_PHRASES}, _policy_text("app"), _policy_text("html")
    )
    assert not problems, "\n".join(problems)


def test_the_guard_catches_one_more_table_one_more_setting_and_a_missing_phrase():
    made_up_tables = "CREATE TABLE IF NOT EXISTS chats (x);\nCREATE TABLE mood_notes (y);"
    assert _uncovered(_tables_in(made_up_tables), TABLE_PHRASES, "database table", "TABLE_PHRASES")
    assert not _uncovered({"chats"}, TABLE_PHRASES, "database table", "TABLE_PHRASES")
    made_up_settings = 'val PORTABLE_SETTINGS: Set<String> = setOf(\n "chunk_size",\n "pin_code",\n)'
    assert _settings_in(made_up_settings) == {"chunk_size", "pin_code"}
    assert _uncovered(_settings_in(made_up_settings), SETTING_PHRASES, "backup setting", "SETTING_PHRASES")
    message = _uncovered({"mood_notes"}, TABLE_PHRASES, "database table", "TABLE_PHRASES")[0]
    assert "update the policy" in message
    # A phrase present in one copy and missing from the other is reported against the other.
    app = "the history of sync runs"
    assert _missing_phrases({"sync_runs": app}, app, "nothing") == [
        "docs/privacy.html does not say 'the history of sync runs' (covers 'sync_runs')"
    ]
    assert _missing_phrases({"sync_runs": app}, "nothing", app) == [
        "PrivacyScreen.kt does not say 'the history of sync runs' (covers 'sync_runs')"
    ]
    assert not _missing_phrases({"sync_runs": app}, app, app)


def test_a_scan_of_no_source_finds_nothing_and_so_fails_the_floor():
    assert _tables_in("") == set() and _settings_in("") == set()

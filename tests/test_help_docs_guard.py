"""DOC-02: keep the Help text, the user guide, the site and the README true.

Each phrase below was once published and was wrong against the code. These tests
fail if one of them comes back, and pin the corrected statements that matter most
(a Delete that warns of a second copy, a Reset that says to export again).
"""

from __future__ import annotations

import re
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
HELP = REPO / "android" / "app" / "src" / "main" / "java" / "com" / "chatmailsync" / "app" / "HelpScreen.kt"
GUIDE = REPO / "docs" / "user-guide.md"
SITE = REPO / "docs" / "index.html"
README = REPO / "README.md"


def _read(p: Path) -> str:
    return p.read_text(encoding="utf-8")


def _flat(p: Path) -> str:
    """Kotlin string concatenation and markdown line wraps, collapsed to one line."""
    text = _read(p)
    text = text.replace('" +\n', "").replace('        "', "")
    return " ".join(text.split())


def test_delete_never_tells_the_user_to_import_again_to_get_the_chat_back() -> None:
    for p in (HELP, GUIDE):
        assert "Import the export file again to bring" not in _flat(p), p.name
        assert "add the export file again to bring it back" not in _flat(p).lower(), p.name


def test_delete_answer_warns_of_a_second_copy() -> None:
    for p in (HELP, GUIDE):
        flat = _flat(p)
        start = flat.index("Delete from list")
        assert "second copy of every message" in flat, p.name
        assert start >= 0


def test_reset_answer_says_to_export_again_and_never_promises_the_file_back() -> None:
    assert "moves its file back to the inbox" not in _read(GUIDE)
    assert "moves its file back to the inbox" not in _flat(GUIDE)
    for p in (HELP, GUIDE):
        flat = _flat(p)
        assert "export the chat again from WhatsApp and share it to" in flat or (
            "export the chat" in flat and "again from WhatsApp and share it to" in flat
        ), p.name


def test_old_auto_import_label_is_gone() -> None:
    for p in (HELP, GUIDE):
        assert "Auto-import from this folder" not in _flat(p), p.name


def test_pull_to_refresh_is_not_promised() -> None:
    assert "Pull the Home list to refresh" not in _flat(HELP)
    assert "Pull the Home list" not in _flat(GUIDE)


def test_files_in_inbox_label_is_gone_from_the_guide() -> None:
    assert "Files in inbox" not in _read(GUIDE)


def test_backup_claim_is_not_stronger_than_the_code() -> None:
    for p in (HELP, GUIDE):
        flat = _flat(p)
        assert "brings the record back by itself" not in flat, p.name
        assert "do not rely on it" in flat, p.name


def test_new_questions_exist_on_both_surfaces() -> None:
    for q in (
        "Is this the same chat?",
        "What does \"Cancel sync\" do?",
        "The sync said an export could not be read and was kept.",
        "I am switching to the F-Droid build.",
    ):
        assert q in _read(GUIDE), q
        assert q.replace('"', '\\"') in _read(HELP), q


def test_site_does_not_mention_a_python_engine() -> None:
    assert "python" not in _read(SITE).lower()


def test_readme_does_not_claim_a_python_runtime_in_the_app() -> None:
    flat = " ".join(_read(README).split())
    assert "carries a Python runtime" not in flat
    assert "will not install on an emulator" not in flat
    assert "to `processed/`" not in flat


# DOC-07: three behaviours shipped without a Help entry or a guide answer. Each phrase below must be
# in BOTH surfaces, so removing it from one of them fails here.
_DOC07_PHRASES = (
    # BUG-30: the lost-folder notice, the status line, and the way out.
    "The app says the watched folder can no longer be read. What do I do?",
    "says the watched folder can no longer be read and to pick it again in Advanced settings, under Watched folder",
    "instead of a plain \"Check failed\"",
    "open Settings -> Advanced -> Watched folder and pick the folder again",
    "a quiet notification says so once, until the folder reads again",
    # UX-17: the two lines under Check interval.
    "What do \"next check around\" and \"Last checked\" under Check interval mean?",
    "next check around 14:30",
    "\"next check due now\" means that time has passed or a check is running",
    "\"automatic checks are off\" means Auto-import is off",
    "you see the interval alone, with no time",
    "It tells you when the app looked, not whether anything was imported.",
    # UX-18: Reset all chats.
    "\"Reset all chats...\"",
    "then asks you to type RESET",
    "All chats or none are reset",
    "While a sync is running both this item and each chat's own Reset button are off",
    "the item is hidden when there are no chats",
)


def test_doc07_help_and_guide_explain_the_lost_folder_the_check_times_and_reset_all() -> None:
    help_text = _flat(HELP).replace('\\"', '"')
    guide_text = " ".join(_read(GUIDE).split())
    for phrase in _DOC07_PHRASES:
        assert phrase in help_text, f"missing from HelpScreen.kt: {phrase}"
        assert phrase in guide_text, f"missing from user-guide.md: {phrase}"


def test_doc07_the_lost_folder_text_matches_the_code() -> None:
    worker = (HELP.parent / "WatchFolderWorker.kt").read_text(encoding="utf-8")
    flat = " ".join(worker.replace('" +\n', "").replace('        "', "").split())
    assert 'FOLDER_LOST_TEXT = "The watched folder can no longer be read. Pick it again in Settings -> Advanced -> Watched folder."' in flat


def test_rel309_the_lost_folder_notice_never_uses_settings_greater_than() -> None:
    worker = (HELP.parent / "WatchFolderWorker.kt").read_text(encoding="utf-8")
    flat = " ".join(worker.replace('" +\n', "").replace('        "', "").split())
    notice = flat.split("FOLDER_LOST_TEXT = ", 1)[1].split('"', 2)[1]
    assert "Settings >" not in notice
    assert "Settings -> Advanced -> Watched folder" in notice


# BUG-32: the sync log's "no messages found - ..." line. Help and the guide may only quote
# endings the code can really produce.
SYNC_MANAGER = (
    REPO / "android" / "core" / "src" / "main" / "kotlin" / "com" / "chatmailsync" / "core" / "mail" / "SyncManager.kt"
)


def _code_endings(code: str) -> set[str]:
    """Endings of "no messages found - <ending>" lines the code can write."""
    endings = set(re.findall(r'no messages found - ([^"$]+)"', code))
    m = re.search(r'no messages found - \$(\w+)"', code)
    if m:
        var = re.escape(m.group(1))
        for decl in re.finditer(rf'val {var}\s*=\s*if\s*\([^)]*\)\s*"([^"]+)"\s*else\s*"([^"]+)"', code):
            endings.update(decl.groups())
    return endings


def _quoted_endings(text: str) -> set[str]:
    """Endings of every "no messages found - <ending>" a text quotes (Kotlin escapes removed)."""
    return set(re.findall(r'"no messages found - ([^"]+)"', text.replace('\\"', '"')))


def _unproducible(code: str, text: str) -> set[str]:
    return _quoted_endings(text) - _code_endings(code)


def test_bug32_help_and_guide_quote_only_lines_the_code_can_write() -> None:
    code = _read(SYNC_MANAGER)
    produced = _code_endings(code)
    assert produced, "found no 'no messages found - ...' line in SyncManager.kt"
    for label, path in (("HelpScreen.kt", HELP), ("docs/user-guide.md", GUIDE)):
        quoted = _quoted_endings(_flat(path))
        assert quoted, f"{label} quotes no 'no messages found - ...' line"
        assert not (quoted - produced), f"{label} quotes lines the code cannot write: {sorted(quoted - produced)}"
        assert "moved to Cannot be read" in quoted, label


def test_bug32_the_guard_can_fail_on_made_up_text() -> None:
    code = (
        'val where = if (moved) "moved to Cannot be read" else "kept in the inbox"\n'
        'stats.errors.add(clean("${file.name}: no messages found - $where"))\n'
    )
    assert _code_endings(code) == {"moved to Cannot be read", "kept in the inbox"}
    ok = 'the log says "no messages found - moved to Cannot be read".'
    assert _unproducible(code, ok) == set()
    bad = 'the log says \\"no messages found - deleted for good\\".'
    assert _unproducible(code, bad) == {"deleted for good"}
    # Code with no such line produces nothing, so every quote is unproducible and the floor trips.
    assert _code_endings("val x = 1") == set()
    assert _unproducible("val x = 1", ok) == {"moved to Cannot be read"}
    # A text that quotes nothing is found out by the floor in the real test.
    assert _quoted_endings("nothing quoted here") == set()


# SEC-29: a changed provider, server or address means the app asks for the password again.
_SEC29_SENTENCE = (
    "It is only ever sent to the mail server you entered it for: if you change the provider, "
    "server or address, the app asks for it again."
)
_SEC29_FIELD_LINE = (
    "Leave the password field blank to keep the currently saved password. "
    "If you change the provider, server or address, enter the app password again. "
    "The password is never shown or logged."
)
MAIL_ACCOUNT = HELP.parent / "MailAccountScreen.kt"


def _has_sentence(flat_text: str, sentence: str) -> bool:
    return sentence in " ".join(flat_text.replace('" +', "").split()).replace('" "', " ")


def test_sec29_help_and_guide_say_the_same_new_sentence() -> None:
    for label, path in (("HelpScreen.kt", HELP), ("docs/user-guide.md", GUIDE)):
        assert _has_sentence(_flat(path), _SEC29_SENTENCE), f"{label} lacks the password-is-asked-again sentence"


def test_sec29_the_line_under_the_field_names_provider_server_and_address() -> None:
    assert _has_sentence(_flat(MAIL_ACCOUNT), _SEC29_FIELD_LINE)


def test_sec29_text_checks_can_fail_on_made_up_text() -> None:
    assert _has_sentence("A. " + _SEC29_SENTENCE + " B.", _SEC29_SENTENCE)
    # The old Help answer, without the sentence.
    assert not _has_sentence("Encrypted on this device. It's never written into the app's settings.", _SEC29_SENTENCE)
    # The sentence reworded to drop one of the three things that can change.
    assert not _has_sentence(
        "It is only ever sent to the mail server you entered it for: if you change the server, the app asks for it again.",
        _SEC29_SENTENCE,
    )
    # The old line under the field.
    assert not _has_sentence(
        "Leave the password field blank to keep the currently saved password. The password is never shown or logged.",
        _SEC29_FIELD_LINE,
    )


# -- UX-23: Android refuses the Downloads folder itself as a watched or exports folder ----------------

APP_SOURCES = REPO / "android" / "app" / "src" / "main" / "java" / "com" / "chatmailsync" / "app"
_REFUSAL = re.compile(r"inside Downloads|Downloads (folder )?itself")
_BACKUP = re.compile(r"backup", re.I)


def _app_strings(text: str) -> str:
    """The Kotlin source without comment lines, with concatenated literals joined."""
    lines = [ln for ln in text.splitlines() if not ln.lstrip().startswith(("//", "*", "/*"))]
    return re.sub(r'"\s*\+\s*"', "", "\n".join(lines))


def _sends_people_to_downloads(text: str) -> list[str]:
    """Sentences that name Downloads as a folder to use. A backup is saved with the file picker, which may."""
    sentences = re.split(r"(?<=[.;:!?])\s+(?=[A-Z(\"*])|\n\s*\n", text)
    return [
        " ".join(s.split())
        for s in sentences
        if "Downloads" in s and not _REFUSAL.search(" ".join(s.split())) and not _BACKUP.search(s)
    ]


def test_no_text_sends_people_to_the_downloads_folder_itself() -> None:
    sources = sorted(APP_SOURCES.glob("*.kt"))
    assert len(sources) > 20
    for p in sources:
        assert _sends_people_to_downloads(_app_strings(_read(p))) == [], p.name
    assert _sends_people_to_downloads(_read(GUIDE)) == []


def test_the_downloads_guard_fires_on_the_old_texts_and_not_on_the_backup_texts() -> None:
    old_screen = "Point the app at the folder WhatsApp saves exports into - usually Downloads. You do this once."
    old_guide = "If your exports always land in the same place (your Downloads folder, or a folder\nyour phone syncs to), the app can collect them."
    assert _sends_people_to_downloads(old_screen)
    assert _sends_people_to_downloads(old_guide)
    assert _sends_people_to_downloads('Settings -> "Save a backup", and choose Downloads or a cloud folder.') == []


def test_the_folder_hint_says_android_refuses_downloads_and_names_a_folder_inside_it() -> None:
    picker = _app_strings(_read(APP_SOURCES / "ImportPickerScreen.kt"))
    assert "Android does not let apps use the Downloads folder itself. Make a folder inside it" in picker
    first_run = _app_strings(_read(APP_SOURCES / "FirstRunScreen.kt"))
    assert "Not Downloads itself, Android refuses that; a folder inside it works." in first_run
    for p in (HELP, GUIDE):
        flat = _flat(p)
        assert "Android does not let any app use the Downloads folder itself, so make a folder inside it" in flat, p.name
    assert "a folder inside Downloads works" in _flat(GUIDE)


# REL-3.0.10: the store listing is read before installing, so it says which exports work.
DESCRIPTION = REPO / "fastlane" / "metadata" / "android" / "en-US" / "full_description.txt"


def test_store_description_names_the_export_languages_in_the_guides_words() -> None:
    description = " ".join(_read(DESCRIPTION).split())
    guide = " ".join(_read(GUIDE).split())
    first = "Exports are read with their photos and files"
    last = "English is the safe choice."
    assert first in description and last in description, "the store description does not say which languages work"
    languages = description[description.index(first) : description.index(last) + len(last)]
    assert languages in guide, f"the user guide does not say: {languages}"
    iphone = "Exports made on an iPhone are not supported."
    assert iphone in description, "the store description does not say that iPhone exports are not supported"
    assert iphone in guide

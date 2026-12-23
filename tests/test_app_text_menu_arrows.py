"""UX-20 guard: the app's own texts write a menu path with "->", as Help does.

Help and the guide already write "Settings -> Advanced". Notices, error lines and result lines
inside the app used "Settings > Advanced", so the same path looked different in two places and
Help's tappable-path linking could not match it. This test scans every string literal in the
app and core Kotlin sources (comments are skipped; adjacent literals joined with "+" are read as
one) and fails on "Settings >". A path in someone else's menu may keep ">" only if it is named
in EXTERNAL_MENUS below, by file and exact text.
"""

from __future__ import annotations

import re
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ROOTS = [
    REPO / "android" / "app" / "src" / "main",
    REPO / "android" / "core" / "src" / "main",
]

# (file name, exact menu path). Another provider's own menu, not ours: Fastmail's web settings.
EXTERNAL_MENUS = {
    ("MailAccountScreen.kt", "Settings > Password & Security"),
}

OWN_MENU = re.compile(r"Settings\s*>(?!=)")
LITERAL = re.compile(r'"(?:[^"\\\n]|\\.)*"')
JOIN = re.compile(r'"\s*\+\s*\n\s*"')


def _code(text: str) -> str:
    """Source without whole-line comments, with '" +\\n "' joins collapsed."""
    lines = [
        ln for ln in text.splitlines()
        if not ln.lstrip().startswith(("//", "*", "/*"))
    ]
    return JOIN.sub("", "\n".join(lines))


def violations(text: str, name: str, allowed=EXTERNAL_MENUS) -> list[str]:
    found = []
    for lit in LITERAL.findall(_code(text)):
        if not OWN_MENU.search(lit):
            continue
        if any(f == name and path in lit for f, path in allowed):
            continue
        found.append(lit)
    return found


def _sources():
    for root in ROOTS:
        yield from sorted(root.rglob("*.kt"))


def test_scan_finds_sources() -> None:
    assert len(list(_sources())) > 20  # a vacuous scan is a failure


def test_no_app_text_writes_a_menu_path_with_a_greater_than_sign() -> None:
    bad = {}
    for p in _sources():
        v = violations(p.read_text(encoding="utf-8"), p.name)
        if v:
            bad[p.name] = v
    assert bad == {}


def test_the_named_external_menu_is_still_there_and_still_allowed() -> None:
    text = (REPO / "android/app/src/main/java/com/chatmailsync/app/MailAccountScreen.kt").read_text(encoding="utf-8")
    assert "Settings > Password & Security" in text
    assert violations(text, "MailAccountScreen.kt") == []


def test_external_menu_is_allowed_only_in_its_own_file() -> None:
    text = 'val x = "Fastmail app passwords come from Settings > Password & Security in Fastmail."'
    assert violations(text, "SomethingElse.kt") != []


def test_old_wording_is_caught_and_each_old_line_is_named() -> None:
    old = {
        "BackgroundHealth.kt": '"Turn off Auto-import in Settings > Advanced and this card goes away."',
        "MainActivity.kt": '"open Settings > Mail account and connect " +\n    "again"',
        "Migration.kt": 'notRestored += "Watched folder (choose it again in Settings > Advanced)"',
        "SyncWorker.kt": 'KEY_ERROR to "open Settings > Mail account and save your email app password."',
        "WatchFolderWorker.kt": 'notify("$lead — open Settings > Mail account and save your IMAP app password")',
    }
    for name, src in old.items():
        assert violations(src, name), name


def test_split_literal_is_caught() -> None:
    assert violations('val s = "open Settings " +\n    "> Advanced"', "X.kt") != []
    assert violations('val s = "open Settings >" +\n    " Advanced"', "X.kt") != []


def test_new_wording_and_ordinary_comparisons_do_not_trip() -> None:
    ok = (
        'val a = "open Settings -> Mail account and save it"\n'
        "if (count > limit) { total = a > b }\n"
        'val msg = "Size > 5 MB"\n'
        "// Settings > Advanced in a comment is not an app text\n"
        " * Settings > Advanced in KDoc\n"
    )
    assert violations(ok, "X.kt") == []

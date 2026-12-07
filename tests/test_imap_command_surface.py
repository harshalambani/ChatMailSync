"""PRIV-06: the IMAP commands the app really sends, and the texts that promise them.

The privacy policy, the help, the user guide, the README, AGENTS.md and the site
all state which IMAP commands the app uses. That list is a promise about what
the software does with someone's mailbox, so it must be the list the code sends.

Two checks, both reading source text only:

* the verbs the Kotlin IMAP code can put on the wire equal DOCUMENTED_COMMANDS;
* every text that lists the commands lists exactly those, and says "ten".

Changing the code means changing DOCUMENTED_COMMANDS and every text in the same
PR; the test fails until they agree. The planted-violation tests at the bottom
prove both checks can fail.
"""

from __future__ import annotations

import re
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
MAIL = REPO / "android" / "core" / "src" / "main" / "kotlin" / "com" / "chatmailsync" / "core" / "mail"
APP = REPO / "android" / "app" / "src" / "main" / "java" / "com" / "chatmailsync" / "app"

# The documented constant. Order is the order the texts list them in.
DOCUMENTED_COMMANDS = (
    "CAPABILITY",
    "LOGIN",
    "LIST",
    "CREATE",
    "SUBSCRIBE",
    "RENAME",
    "EXAMINE",
    "UID SEARCH",
    "APPEND",
    "LOGOUT",
)
COUNT_WORD = "ten"

# Texts that list every command (verb list must follow "ten commands").
LISTING_TEXTS = {
    "PrivacyScreen.kt": APP / "PrivacyScreen.kt",
    "docs/privacy.html": REPO / "docs" / "privacy.html",
    "HelpScreen.kt": APP / "HelpScreen.kt",
    "docs/user-guide.md": REPO / "docs" / "user-guide.md",
    "README.md": REPO / "README.md",
    "AGENTS.md": REPO / "AGENTS.md",
}
# The site's front page only states the count and points at the policy.
COUNT_ONLY_TEXTS = {"docs/index.html": REPO / "docs" / "index.html"}

# Lines that call runCommand(...) with a command built at run time (APPEND is
# assembled from parts); each is accounted for by the "APPEND" list below.
ASSEMBLED = re.compile(r'runCommand\(parts\.joinToString')
PARTS = re.compile(r'mutableListOf\("([A-Z]+)"')
RUN = re.compile(r'runCommand\(\s*"((?:UID )?[A-Z]+)')
WRITE = re.compile(r'writeLine\("\$\w+ ([A-Z]+)')


def wire_verbs(sources: list[str]) -> tuple[set[str], list[str]]:
    """Verbs the given Kotlin sources can send, and any command call site not understood."""
    verbs: set[str] = set()
    unknown: list[str] = []
    for src in sources:
        for line in src.splitlines():
            stripped = line.strip()
            if stripped.startswith(("//", "*", "/*")) or "fun runCommand" in line or "fun writeLine" in line:
                continue
            if "runCommand(" in line:
                m = RUN.search(line)
                if m:
                    verbs.add(m.group(1))  # "UID SEARCH" is captured as one two-word verb
                elif not ASSEMBLED.search(line):
                    unknown.append(stripped)
            if "writeLine(" in line:
                m = WRITE.search(line)
                if m:
                    verbs.add(m.group(1))
                elif not re.search(r"writeLine\((?:line|raw|text|bytes|data)\b", line) and "writeLine(\"$tag $commandLine\")" not in line:
                    unknown.append(stripped)
            m = PARTS.search(line)
            if m:
                verbs.add(m.group(1))
    return verbs, unknown


def _flatten(text: str) -> str:
    """Join Kotlin string pieces, drop tags and backticks, collapse whitespace."""
    text = re.sub(r'"\s*\+\s*"', "", text)
    text = re.sub(r"<[^>]+>", "", text)
    text = text.replace("`", "")
    return re.sub(r"\s+", " ", text)


def missing_verbs(text: str, label: str = "") -> list[str]:
    """Documented commands absent from the list that follows "<count> commands"."""
    flat = _flatten(text)
    m = re.search(rf"\b{COUNT_WORD} commands\b", flat)
    if not m:
        return ["<no '%s commands' phrase>" % COUNT_WORD]
    # The list runs from the count to the last documented verb; later prose may repeat a verb.
    tail = flat[m.end() :]
    stop = re.search(rf"(?<![A-Za-z]){re.escape(DOCUMENTED_COMMANDS[-1])}(?![A-Za-z])", tail)
    window = tail[: stop.end()] if stop else tail[:400]
    # the verbs, in order, as whole words
    pos = 0
    out = []
    for verb in DOCUMENTED_COMMANDS:
        i = re.search(rf"(?<![A-Za-z]){re.escape(verb)}(?![A-Za-z])", window[pos:])
        if not i:
            out.append(verb)
        else:
            pos += i.end()
    return out


def _main_sources() -> list[str]:
    return [p.read_text(encoding="utf-8") for p in sorted(MAIL.glob("*.kt"))]


def test_the_code_sends_exactly_the_documented_commands() -> None:
    sources = _main_sources()
    assert len(sources) > 10, "the :core mail sources were not found"
    verbs, unknown = wire_verbs(sources)
    assert not unknown, f"a command call this guard does not understand: {unknown}"
    assert verbs == set(DOCUMENTED_COMMANDS), (
        f"sent but undocumented: {sorted(verbs - set(DOCUMENTED_COMMANDS))}; "
        f"documented but not sent: {sorted(set(DOCUMENTED_COMMANDS) - verbs)}"
    )
    assert len(DOCUMENTED_COMMANDS) == 10 and COUNT_WORD == "ten"


def test_the_app_module_sends_no_imap_command_itself() -> None:
    for p in sorted(APP.glob("*.kt")):
        src = p.read_text(encoding="utf-8")
        verbs, _ = wire_verbs([src])
        assert not verbs, f"{p.name} sends IMAP commands {sorted(verbs)}; they belong in :core"


def test_every_listing_text_lists_the_documented_commands() -> None:
    for label, path in LISTING_TEXTS.items():
        assert path.exists(), label
        missing = missing_verbs(path.read_text(encoding="utf-8"), label)
        assert not missing, f"{label} does not list: {missing}"


def test_the_front_page_states_the_count() -> None:
    for label, path in COUNT_ONLY_TEXTS.items():
        assert re.search(rf"\b{COUNT_WORD} (?:mail )?commands\b", _flatten(path.read_text(encoding="utf-8"))), label


def test_no_text_still_claims_four_commands() -> None:
    stale = re.compile(r"\b(?:four|4) (?:mail |mailbox )?commands\b", re.I)
    for label, path in {**LISTING_TEXTS, **COUNT_ONLY_TEXTS}.items():
        assert not stale.search(_flatten(path.read_text(encoding="utf-8"))), label


# ---------------------------------------------------------------------------
# Planted violations: prove each check can fail.
# ---------------------------------------------------------------------------


def test_planted_extra_verb_is_seen() -> None:
    real = _main_sources()
    planted = real + ['    override fun fetch(): ImapResult = runCommand("FETCH 1 BODY[]")\n']
    verbs, _ = wire_verbs(planted)
    assert "FETCH" in verbs and verbs != set(DOCUMENTED_COMMANDS)


def test_planted_unparsed_call_is_not_ignored() -> None:
    _, unknown = wire_verbs(['x = runCommand(someVariable)\n'])
    assert unknown


def test_planted_dropped_verb_is_seen() -> None:
    text = LISTING_TEXTS["README.md"].read_text(encoding="utf-8")
    assert missing_verbs(text) == []
    dropped = re.sub(r"`EXAMINE`,\s+", "", text, count=1)
    assert dropped != text
    assert missing_verbs(dropped) == ["EXAMINE"]
    assert missing_verbs(text.replace("ten commands", "four commands")) != []

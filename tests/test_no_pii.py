"""PRIV-07: CI guard for credentials and personal data in tracked files.

Every tracked text file is scanned two ways:

(a) Hash match. Each email-shaped token, phone-shaped token and run of 1 to 3 words is HMAC-SHA256'd
    with the secret key (env var PII_HASH_KEY) and looked up in ``tests/pii_hashes.txt``. The repo
    is public, so the list holds keyed hashes only: a plain hash of a guessed value could be
    confirmed, a keyed one cannot.
(b) Shape check. Any email address or phone number that is not on the allow list below fails.

Failure messages never show the matched text (CI logs are public): only ``file:line``, the kind
(hash, email or phone) and, for a hash hit, the first 8 hex of the hash. The key is never echoed.

A missing or empty PII_HASH_KEY FAILS the guard; it never skips. For a local run set it to any
value (the shape check still runs; hash hits need the owner's real key). To add a value to the
list, the owner runs ``python tools/pii_hash.py --key-file <keyfile>`` and pastes the printed hex
into ``tests/pii_hashes.txt``.
"""

from __future__ import annotations

import importlib.util
import os
import re
import subprocess
from pathlib import Path

import pytest

REPO_ROOT = Path(__file__).resolve().parent.parent
HASH_LIST = REPO_ROOT / "tests" / "pii_hashes.txt"
KEY_ENV = "PII_HASH_KEY"

_spec = importlib.util.spec_from_file_location("pii_hash", REPO_ROOT / "tools" / "pii_hash.py")
pii_hash = importlib.util.module_from_spec(_spec)
assert _spec.loader is not None
_spec.loader.exec_module(pii_hash)

# ---------------------------------------------------------------------------------------------
# Allow list for the shape check (b). Everything not matched here fails.
# ---------------------------------------------------------------------------------------------
ALLOWED_EMAILS = {
    "chat.mail.sync+privacy@gmail.com",
    "chat.mail.sync+stores@gmail.com",
    "chat-mail-sync-testers@googlegroups.com",
    # Synthetic placeholders that tracked test and golden files already use. Each is an exact address
    # (nothing is matched by pattern); PRIV-07's PR body names file:line for every one.
    "x@y.z", "a@b.c", "q@r.s", "a@b.com", "a@x.com", "b@x.com", "me@x.com", "meera@x.com",
    "u0000@b.com",
    "someone@acme.co", "someone@gmail.com", "someone@outlook.com", "someone@msn.com",
    "someone@live.com", "someone@hotmail.co.uk", "someone@googlemail.com", "victim@gmail.com",
    "meera.iyer@yahoo.com", "meera.iyer@gmail.com", "meera.iyer@notgmail.com.example.net",
}
# Phone numbers the tracked tests and goldens use as obvious placeholders (sequential or zero
# filled), as digits only. Matched exactly, in any written form.
ALLOWED_PHONE_DIGITS = {"919876543210", "9876543210", "919000000001", "9000000000"}
# Domains that are reserved for examples and tests (RFC 2606 / 6761) or mean "no real mailbox".
ALLOWED_DOMAINS = {"example.com", "example.org", "example.net", "test", "invalid", "localhost"}
# Local parts that mean "nobody reads this".
_NOREPLY_RE = re.compile(r"^(?:no[-_.]?reply|donotreply|do[-_.]not[-_.]reply)(?:\+.*)?$")

# Phone shapes. A bare digit run is only a phone when it is exactly ten digits starting 6-9 (an
# Indian mobile) with no word character, dot, plus or hyphen touching it, so versionCodes (short),
# epoch timestamps (start with 1, 10 or 13 digits), SHAs (hex letters touch the digits) and dates
# (8 digits in 4-2-2 groups) never match.
_PHONE_SHAPES = (
    # international: +CC then digit groups
    re.compile(r"(?<![\w.+])\+\d{1,3}[ .-]?\(?\d{1,5}\)?(?:[ .-]?\d{2,5}){1,4}(?![\w])"),
    # three digit groups with separators
    re.compile(r"(?<![\w.-])\(?\d{2,5}\)?[ .-]\d{3,5}[ .-]\d{3,5}(?![\w.-])"),
    # Indian mobile written as two groups of five
    re.compile(r"(?<![\w.+-])[6-9]\d{4}[ -]\d{5}(?![\w.-])"),
    # bare ten digits
    re.compile(r"(?<![\w.+-])[6-9]\d{9}(?![\w.-])"),
)

# Files that are not scanned at all. Binary files are skipped by content, not listed here.
SKIP_PATHS: frozenset[str] = frozenset()


def _digit_count(text: str) -> int:
    return sum(ch.isdigit() for ch in text)


def email_is_allowed(address: str) -> bool:
    addr = address.lower()
    if addr in {e.lower() for e in ALLOWED_EMAILS}:
        return True
    local, _, domain = addr.rpartition("@")
    if _NOREPLY_RE.match(local):
        return True
    if domain in ALLOWED_DOMAINS:
        return True
    return domain.rsplit(".", 1)[-1] in {"test", "invalid", "localhost", "example"}


def shape_hits(line: str):
    """Yield "email" or "phone" for each disallowed shape on one line (never the text)."""
    for m in pii_hash.EMAIL_RE.finditer(line):
        if not email_is_allowed(m.group(0)):
            yield "email"
    seen: list[tuple[int, int]] = []
    for pattern in _PHONE_SHAPES:
        for m in pattern.finditer(line):
            if not 10 <= _digit_count(m.group(0)) <= 15:
                continue
            if any(s < m.end() and m.start() < e for s, e in seen):
                continue
            seen.append((m.start(), m.end()))
            if "".join(ch for ch in m.group(0) if ch.isdigit()) in ALLOWED_PHONE_DIGITS:
                continue
            yield "phone"


def load_hashes(path: Path = HASH_LIST) -> set[str]:
    hashes = set()
    for raw in path.read_text(encoding="utf-8").splitlines():
        entry = raw.split("#", 1)[0].strip().lower()
        if entry:
            hashes.add(entry)
    return hashes


def read_key(env: dict | None = None) -> bytes:
    key = (os.environ if env is None else env).get(KEY_ENV, "")
    if not key.strip():
        pytest.fail(
            f"{KEY_ENV} is missing or empty. The personal-data guard never skips: set it "
            "(any value works for a local run; CI passes secrets.PII_HASH_KEY).",
            pytrace=False,
        )
    # Stripped, exactly like tools/pii_hash.py strips the key file: a secret saved with a trailing
    # newline or space must still give the owner's hashes.
    return key.strip().encode("utf-8")


def tracked_files() -> list[str]:
    out = subprocess.run(
        ["git", "ls-files", "-z"], cwd=REPO_ROOT, capture_output=True, check=True
    ).stdout
    return [p.decode("utf-8") for p in out.split(b"\0") if p]


def read_text(path: Path) -> str | None:
    """The file's text, or None for a binary file."""
    try:
        data = path.read_bytes()
    except OSError:
        return None
    if b"\0" in data[:8192]:
        return None
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return None


def scan(paths: list[Path], base: Path, key: bytes, hashes: set[str]) -> list[str]:
    """Return one message per hit: ``file:line kind`` (+ first 8 hex for a hash hit)."""
    hits: list[str] = []
    cache: dict[tuple[str, str], str | None] = {}
    for path in paths:
        text = read_text(path)
        if text is None:
            continue
        rel = str(path.relative_to(base)).replace("\\", "/")
        for lineno, line in enumerate(text.splitlines(), start=1):
            for kind in shape_hits(line):
                hits.append(f"{rel}:{lineno} {kind}-shape")
            if not hashes:
                continue
            for kind, canon in pii_hash.hash_candidates(line):
                ck = (kind, canon)
                if ck not in cache:
                    digest = pii_hash.hmac_hex(key, canon)
                    cache[ck] = digest if digest in hashes else None
                digest = cache[ck]
                if digest is not None:
                    hits.append(f"{rel}:{lineno} hash({kind}) {digest[:8]}")
    return hits


# ---------------------------------------------------------------------------------------------
# The guard
# ---------------------------------------------------------------------------------------------
def test_no_personal_data_in_tracked_files():
    key = read_key()
    paths = [REPO_ROOT / rel for rel in tracked_files() if rel not in SKIP_PATHS]
    hits = scan(paths, REPO_ROOT, key, load_hashes())
    assert not hits, (
        "personal data or a credential-shaped value was found in tracked files "
        "(file:line and kind only, the text is withheld): " + "; ".join(hits)
    )


# ---------------------------------------------------------------------------------------------
# Tests of the guard itself (synthetic data only)
# ---------------------------------------------------------------------------------------------
# The planted values below are assembled at runtime so this file itself holds no email or phone
# literal for the guard to find (the guard scans this file like every other tracked file).
PLANT_EMAIL = "meera.iyer" + chr(64) + "somewhere-real." + "in"
_P = ("91234", "56789")
PLANT_PHONES = (
    "+91 " + _P[0] + " " + _P[1],
    _P[0] + " " + _P[1],
    _P[0] + _P[1],
    "(022) " + "2345 " + "6789",
    "+1-415-" + "555-" + "0100",
)
TEST_KEY = b"synthetic-test-key-not-a-secret"
OTHER_KEY = b"another-synthetic-key"


def _plant(tmp_path, text, name="planted.txt"):
    f = tmp_path / name
    f.write_text(text + "\n", encoding="utf-8")
    return f


def _hash(value, key=TEST_KEY):
    return pii_hash.hash_value(key, value)


def test_a_planted_email_that_is_not_allowed_fails(tmp_path):
    f = _plant(tmp_path, f"contact {PLANT_EMAIL} for details")
    assert scan([f], tmp_path, TEST_KEY, set()) == ["planted.txt:1 email-shape"]


def test_a_planted_phone_number_fails(tmp_path):
    for number in PLANT_PHONES:
        text = f"call {number} now"
        f = _plant(tmp_path, text)
        assert scan([f], tmp_path, TEST_KEY, set()) == ["planted.txt:1 phone-shape"], text


def test_allowlisted_addresses_pass(tmp_path):
    text = (
        "chat.mail.sync+privacy@gmail.com chat.mail.sync+stores@gmail.com "
        "chat-mail-sync-testers@googlegroups.com noreply@github.com no-reply@accounts.example "
        "rohan.mehta@example.com meera@example.org user@mail.test"
    )
    assert scan([_plant(tmp_path, text)], tmp_path, TEST_KEY, set()) == []


def test_numbers_that_are_not_phones_pass(tmp_path):
    text = (
        "versionCode = 54 released 2026-12-12 sha 7df7c90a1b2c3d4e5f60718293a4b5c6d7e8f901 "
        "epoch 1765500000 millis 1765500000000L build 3.0.8 id 12345678 size 21278"
    )
    assert scan([_plant(tmp_path, text)], tmp_path, TEST_KEY, set()) == []


def test_a_value_whose_keyed_hash_is_listed_fails(tmp_path):
    hashes = {_hash("Meera Iyer")}
    f = _plant(tmp_path, "sample chat with Meera Iyer today")
    hits = scan([f], tmp_path, TEST_KEY, hashes)
    assert hits == [f"planted.txt:1 hash(name) {_hash('Meera Iyer')[:8]}"]


def test_the_same_value_under_a_different_key_does_not_match(tmp_path):
    hashes = {_hash("Meera Iyer", OTHER_KEY)}
    f = _plant(tmp_path, "sample chat with Meera Iyer today")
    assert scan([f], tmp_path, TEST_KEY, hashes) == []


def test_name_variants_still_match(tmp_path):
    hashes = {_hash("Rohan Mehta")}
    for text in ("ROHAN MEHTA wrote", "rohan   mehta wrote", "Rohan Mehta wrote",
                 "from Rohan Mehta, today", "  Rohan Mehta  ", "(Rohan Mehta)"):
        f = _plant(tmp_path, text)
        assert len(scan([f], tmp_path, TEST_KEY, hashes)) == 1, text
    # a different two-word run does not match
    assert scan([_plant(tmp_path, "Rohan Shah wrote")], tmp_path, TEST_KEY, hashes) == []


def test_a_single_word_and_a_three_word_name_match(tmp_path):
    hashes = {_hash("Priya"), _hash("Anaya Devi Rao")}
    assert len(scan([_plant(tmp_path, "hello Priya")], tmp_path, TEST_KEY, hashes)) == 1
    assert len(scan([_plant(tmp_path, "hello Anaya  Devi Rao")], tmp_path, TEST_KEY, hashes)) == 1


def test_hashed_email_and_phone_match_in_any_written_form(tmp_path):
    hashes = {_hash("Meera.Iyer@Example.COM"), _hash("98765 43210")}
    # the email is example.com so only the hash can catch it
    f = _plant(tmp_path, "mail meera.iyer@example.com")
    assert [h.split()[1] for h in scan([f], tmp_path, TEST_KEY, hashes)] == ["hash(email)"]
    for text in ("+91 98765 43210", "09876543210", "98765-43210"):
        got = scan([_plant(tmp_path, f"tel {text}")], tmp_path, TEST_KEY, hashes)
        assert any("hash(phone)" in h for h in got), text


def test_a_missing_or_empty_key_fails_and_does_not_skip():
    for env in ({}, {KEY_ENV: ""}, {KEY_ENV: "   "}):
        with pytest.raises(pytest.fail.Exception) as info:
            read_key(env)
        assert KEY_ENV in str(info.value)
    assert read_key({KEY_ENV: "x"}) == b"x"


def test_a_key_with_stray_whitespace_gives_the_same_hashes(tmp_path):
    hashes = {_hash("Meera Iyer")}
    f = _plant(tmp_path, "sample chat with Meera Iyer today")
    for env_value in (TEST_KEY.decode(), TEST_KEY.decode() + "\n", "  " + TEST_KEY.decode() + " \r\n"):
        key = read_key({KEY_ENV: env_value})
        assert key == TEST_KEY
        assert len(scan([f], tmp_path, key, hashes)) == 1, repr(env_value)


def test_failure_output_never_contains_the_value_or_the_key(tmp_path):
    secret_name = "Meera Iyer"
    hashes = {_hash(secret_name)}
    texts = [
        f"{secret_name} wrote to {PLANT_EMAIL} or {PLANT_PHONES[0]}",
    ]
    f = _plant(tmp_path, texts[0])
    out = " ".join(scan([f], tmp_path, TEST_KEY, hashes))
    for forbidden in ("Meera", "Iyer", "meera", "somewhere-real", "91234", "56789",
                      TEST_KEY.decode(), _hash(secret_name)):
        assert forbidden not in out, forbidden
    assert out.count("planted.txt:1") == 3  # name hash, email shape, phone shape
    # a hash hit shows exactly the first 8 hex and no more
    assert _hash(secret_name)[:8] in out and _hash(secret_name)[:9] not in out


def test_binary_files_are_skipped(tmp_path):
    f = tmp_path / "blob.bin"
    f.write_bytes(b"\x00\x01 " + PLANT_EMAIL.encode() + b" \x00")
    assert scan([f], tmp_path, TEST_KEY, set()) == []


def test_the_hash_list_is_well_formed():
    assert HASH_LIST.exists()
    for raw in HASH_LIST.read_text(encoding="utf-8").splitlines():
        entry = raw.split("#", 1)[0].strip()
        assert entry == "" or re.fullmatch(r"[0-9a-f]{64}", entry), "bad line in pii_hashes.txt"


def test_the_workflow_passes_the_key_to_the_test_step():
    wf = (REPO_ROOT / ".github" / "workflows" / "tests.yml").read_text(encoding="utf-8")
    assert "PII_HASH_KEY: ${{ secrets.PII_HASH_KEY }}" in wf


def test_the_owner_script_prints_only_the_hash(tmp_path, monkeypatch, capsys):
    keyfile = tmp_path / "key.txt"
    keyfile.write_bytes(TEST_KEY + b"\n")
    answers = iter(["  ROHAN   Mehta ", ""])
    monkeypatch.setattr(pii_hash.getpass, "getpass", lambda prompt="": next(answers))
    assert pii_hash._main(["--key-file", str(keyfile)]) == 0
    out = capsys.readouterr().out
    assert _hash("Rohan Mehta") in out.split()
    for forbidden in ("rohan", "mehta", TEST_KEY.decode()):
        assert forbidden not in out.lower()


def test_the_owner_script_has_no_default_key_path():
    with pytest.raises(SystemExit):
        pii_hash._main([])


def test_the_guard_has_no_file_exemptions_and_scans_itself():
    assert SKIP_PATHS == frozenset()
    assert "tests/test_no_pii.py" in tracked_files()

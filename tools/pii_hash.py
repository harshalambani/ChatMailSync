"""PRIV-07: keyed hashing for the personal-data guard (tests/test_no_pii.py).

Two jobs in one file, so the guard and the owner's script can never disagree on how a value is
normalized:

* the library: ``normalize``, ``hmac_hex`` and the candidate extractors the guard scans with;
* the owner's script: ``python tools/pii_hash.py --key-file <path>`` prompts for each value with
  getpass (no echo) and prints ONLY the lowercase hex HMAC-SHA256 to paste into
  ``tests/pii_hashes.txt``. It never prints, logs or writes the value or the key.

Why a keyed hash: the repo is public, so a plain hash of a guessed name or number could be
confirmed by anyone. With a secret key (env var PII_HASH_KEY in CI) the list reveals nothing.

Normalization (identical for the script and the guard):

* Unicode NFC, strip, casefold, runs of inner whitespace collapsed to one space.
* An email is one whole token (``name@host``).
* A phone number is its digits only; the guard also tries the last 10 digits, so a national number
  enters the list once and matches the same number written with a country code.
* A name is a run of 1 to 3 words separated by whitespace only (punctuation around a word is
  ignored). Enter names as plain words.
"""

from __future__ import annotations

import argparse
import getpass
import hashlib
import hmac
import re
import sys
import unicodedata
from pathlib import Path

# One email token. Matches the whole address, local part and domain.
EMAIL_RE = re.compile(r"(?<![\w.+%-])[\w.+%-]+@[\w-]+(?:\.[\w-]+)+")

# A phone-shaped token for the hash match: 7 to 15 digits with optional + and separators.
PHONE_HASH_RE = re.compile(r"(?<![\w.])\+?\d(?:[\d ().-]{5,18})\d(?![\w])")

# A word: letters or digits, with an inner apostrophe, dot or hyphen allowed (O'Neil, A.B, Anne-Marie).
_WORD_RE = re.compile(r"[^\W_]+(?:['’.-][^\W_]+)*")


def normalize(value: str) -> str:
    """Return the canonical form of one value: NFC, stripped, casefolded, spaces collapsed."""
    text = unicodedata.normalize("NFC", value).strip().casefold()
    return re.sub(r"\s+", " ", text)


def _digits(value: str) -> str:
    return "".join(ch for ch in value if ch.isdigit())


def looks_like_email(value: str) -> bool:
    return EMAIL_RE.fullmatch(value.strip()) is not None


def looks_like_phone(value: str) -> bool:
    stripped = value.strip()
    if not re.fullmatch(r"\+?[\d ().-]+", stripped):
        return False
    return 7 <= len(_digits(stripped)) <= 15


def canonical(value: str) -> str:
    """The string that is keyed: email as a whole token, phone as digits, anything else as words."""
    if looks_like_email(value):
        return normalize(value)
    if looks_like_phone(value):
        return _digits(value)
    return normalize(value)


def hmac_hex(key: bytes, canonical_value: str) -> str:
    return hmac.new(key, canonical_value.encode("utf-8"), hashlib.sha256).hexdigest()


def hash_value(key: bytes, value: str) -> str:
    """HMAC-SHA256 (lowercase hex) of the canonical form of ``value``."""
    return hmac_hex(key, canonical(value))


def word_runs(line: str):
    """Yield every run of 1 to 3 words separated by whitespace only, already normalized."""
    words = [(m.start(), m.end(), m.group(0)) for m in _WORD_RE.finditer(line)]
    for i in range(len(words)):
        parts = [words[i][2]]
        yield normalize(parts[0])
        for j in (i + 1, i + 2):
            if j >= len(words) or line[words[j - 1][1] : words[j][0]].strip():
                break
            parts.append(words[j][2])
            yield normalize(" ".join(parts))


def hash_candidates(line: str):
    """Yield (kind, canonical_string) for everything on a line that the list could name."""
    for m in EMAIL_RE.finditer(line):
        yield "email", normalize(m.group(0))
    for m in PHONE_HASH_RE.finditer(line):
        digits = _digits(m.group(0))
        if 7 <= len(digits) <= 15:
            yield "phone", digits
            if len(digits) > 10:
                yield "phone", digits[-10:]
    for run in word_runs(line):
        yield "name", run


def _main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Print the keyed hash (HMAC-SHA256, hex) of each value you type. Values are read "
        "with no echo; neither the values nor the key are ever printed or stored."
    )
    parser.add_argument("--key-file", required=True, help="file holding the secret key (one line)")
    args = parser.parse_args(argv)
    key = Path(args.key_file).read_bytes().strip()
    if not key:
        print("the key file is empty", file=sys.stderr)
        return 2
    print("Enter a value and press Enter (empty line to finish). Nothing you type is shown.")
    while True:
        value = getpass.getpass("value: ")
        if not value.strip():
            return 0
        print(hash_value(key, value))


if __name__ == "__main__":
    raise SystemExit(_main())

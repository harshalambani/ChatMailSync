"""Guard: src/*.py is frozen (D38). Every fix lands in Kotlin only.

The Python core under ``src/`` is no longer shipped or changed: the Android app runs the Kotlin
port in ``android/core``, and the Python files stay as the reference the golden fixtures were
generated from. Even a comment edit moves the fixtures' provenance, so the rule is absolute and
this test enforces it: the SHA-256 of each of the 13 files is pinned below. The test fails when a
file changes, when a new ``src/*.py`` appears, and when one disappears.

Hashes are of the bytes as stored in the repo (LF line endings, per ``.gitattributes``:
``* text=auto``), so they are the same on Windows and Linux checkouts.

If you are here because this test failed: do NOT edit the hashes to make it pass. Put the fix in
Kotlin (``android/core``). Only the owner can lift the freeze, by a recorded decision that
supersedes D38; the hashes are then re-pinned in the same change.
"""

from __future__ import annotations

import hashlib
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
SRC_DIR = REPO_ROOT / "src"

FROZEN_SHA256 = {
    "__init__.py": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
    "android_api.py": "77e8e1d822ae6355f576f3a835c5683cac42627a1d328146a73bd1c3ecead5b7",
    "config.py": "283620652952c7b2ccbac04a840635b9ab59e6a4cd1d2cfea73bb35f8471e83a",
    "html_renderer.py": "71eaceeb7a0923c8a2560e9d6282211130d87d0dc10c56d25b4356adc9ad3b18",
    "mail_client.py": "35dde29cd6b7a2a7266d1109dafefd3141ee0532cbf55c1f8cc0fb9c75ecbd41",
    "mail_index.py": "36221314b58270162398efb9bed8c92f28d4e72f9a862a62540f8d51208c75fd",
    "media_extractor.py": "df252ba5b45b1776f97db761e98b71b14fd697b107ca2d54788b511c57cb2bbf",
    "migration.py": "ee12003fb066e0a3a766d9cc652efdfd75c6277a1181c2cb7b38d7b9188fdb94",
    "parser.py": "119122e9e8041d1973834310501607209d67ac3e23903d2b7b42de5fc0c0b366",
    "progress.py": "8f92bf6faed0cc26d09f911d0c22768efbb1b7257877083ddce7144899cccb9b",
    "self_sender.py": "02c3451bca8401c6533faac2ed5601df61f598757f2886c46b6a16e9369ce119",
    "state.py": "92ed46ad4e4b6b245b908dbfb42cf5dd31636f45bf661685f14f1f43568b1982",
    "sync_manager.py": "6e1cbea4cccea175b69a4765467df028efdd9da8a40b38d2b45304e9454ebbfe",
}

_MESSAGE = (
    "src/*.py is FROZEN (D38): fixes go in Kotlin (android/core), never in the Python files. "
    "Do not edit the pinned hashes to make this pass."
)


def frozen_problems(src_dir: Path, pinned: dict[str, str]) -> list[str]:
    """What differs between the ``*.py`` files in ``src_dir`` and the pinned hashes."""
    found = {p.name: p for p in src_dir.glob("*.py")}
    problems: list[str] = []
    for name in sorted(pinned):
        if name not in found:
            problems.append(f"removed: src/{name}")
        elif hashlib.sha256(found[name].read_bytes()).hexdigest() != pinned[name]:
            problems.append(f"changed: src/{name}")
    for name in sorted(set(found) - set(pinned)):
        problems.append(f"added: src/{name}")
    return problems


def test_src_py_is_frozen():
    problems = frozen_problems(SRC_DIR, FROZEN_SHA256)
    assert not problems, _MESSAGE + "\n" + "\n".join(problems)


def test_the_pin_list_covers_thirteen_files():
    # A silent shrink of the list would weaken the guard without failing anything.
    assert len(FROZEN_SHA256) == 13


# NEGATIVE (planted violations): the check really reports each kind of change.
def _copy_src(tmp_path: Path) -> Path:
    dst = tmp_path / "src"
    dst.mkdir()
    for name in FROZEN_SHA256:
        (dst / name).write_bytes((SRC_DIR / name).read_bytes())
    return dst


def test_an_untouched_copy_passes(tmp_path):
    assert frozen_problems(_copy_src(tmp_path), FROZEN_SHA256) == []


def test_a_changed_file_is_reported(tmp_path):
    dst = _copy_src(tmp_path)
    with open(dst / "parser.py", "ab") as fh:
        fh.write(b"# a comment is enough\n")
    assert frozen_problems(dst, FROZEN_SHA256) == ["changed: src/parser.py"]


def test_a_changed_line_ending_is_reported(tmp_path):
    dst = _copy_src(tmp_path)
    data = (dst / "config.py").read_bytes()
    (dst / "config.py").write_bytes(data.replace(b"\n", b"\r\n"))
    assert frozen_problems(dst, FROZEN_SHA256) == ["changed: src/config.py"]


def test_an_added_file_is_reported(tmp_path):
    dst = _copy_src(tmp_path)
    (dst / "new_module.py").write_text("x = 1\n")
    assert frozen_problems(dst, FROZEN_SHA256) == ["added: src/new_module.py"]


def test_a_removed_file_is_reported(tmp_path):
    dst = _copy_src(tmp_path)
    (dst / "state.py").unlink()
    assert frozen_problems(dst, FROZEN_SHA256) == ["removed: src/state.py"]

"""SEC-31: the test packages are locked by hash, installed with --require-hashes,
and Dependabot waits before taking a new pip version.

The YAML files are read as text (no YAML package), like the other workflow tests.
"""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
INSTALL_COMMAND = "python -m pip install --require-hashes -r requirements-dev-lock.txt"
HASH_RE = re.compile(r"^--hash=sha256:[0-9a-f]{64}$")
MIN_COOLDOWN_DAYS = 7


def _norm(name: str) -> str:
    return re.sub(r"[-_.]+", "-", name).lower()


def _requirement_lines(text: str) -> list:
    return [ln.strip() for ln in text.splitlines() if ln.strip() and not ln.strip().startswith("#")]


def _declared_pins(text: str) -> dict:
    pins = {}
    for line in _requirement_lines(text):
        name, _, version = line.partition("==")
        pins[_norm(name)] = version
    return pins


def _lock_entries(text: str) -> dict:
    """name -> (version or None when not pinned with ==, [hash tokens])."""
    entries = {}
    for raw in text.replace("\\\n", " ").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        match = re.match(r"^([A-Za-z0-9_.-]+)(.*)$", parts[0])
        pinned = re.match(r"^==([^\s;<>=!~]+)$", match.group(2))
        entries[_norm(match.group(1))] = (
            pinned.group(1) if pinned else None,
            [p for p in parts[1:] if p.startswith("--hash")],
        )
    return entries


def lock_problems(dev_text: str, lock_text: str) -> list:
    problems = []
    entries = _lock_entries(lock_text)
    for name, version in _declared_pins(dev_text).items():
        if name not in entries:
            problems.append(f"{name} is in requirements-dev.txt but not in the lock")
        elif entries[name][0] != version:
            problems.append(f"{name}: dev file says {version}, lock says {entries[name][0]}")
    if "colorama" not in entries:
        problems.append("colorama is not in the lock: it was made again on Linux, but pytest needs it on Windows")
    for name, (version, hashes) in entries.items():
        if version is None:
            problems.append(f"{name} is not pinned with ==")
        if not hashes:
            problems.append(f"{name} has no hash")
        for token in hashes:
            if not HASH_RE.match(token):
                problems.append(f"{name} has a malformed hash: {token}")
    return problems


PIP_INSTALL_RE = re.compile(r"\bpip3?\b[^\n#|;&]*\binstall\b")


def install_lines(text: str) -> list:
    """Every non-comment line that runs pip install (pip3, extra spaces, options between)."""
    return [ln.strip() for ln in text.splitlines()
            if not ln.strip().startswith("#") and PIP_INSTALL_RE.search(ln)]


def unhashed_installs(text: str) -> list:
    """Every pip install line without --require-hashes."""
    return [ln for ln in install_lines(text) if "--require-hashes" not in ln]


def pip_cooldown_days(text: str):
    """The default-days of the pip entry, or None when that entry has none."""
    block = None
    for chunk in re.split(r"(?m)^  - package-ecosystem:", text)[1:]:
        if chunk.strip().startswith('"pip"'):
            block = chunk
    if block is None:
        return None
    match = re.search(r"(?m)^    cooldown:\s*\n(?:\s*#.*\n)*\s+default-days:\s*(\d+)", block)
    return int(match.group(1)) if match else None


def _read(rel: str) -> str:
    return (ROOT / rel).read_text(encoding="utf-8")


# ---- the real files ---------------------------------------------------------

def test_the_dev_lock_holds_every_dev_requirement_with_hashes():
    assert lock_problems(_read("requirements-dev.txt"), _read("requirements-dev-lock.txt")) == []


def test_the_lock_is_not_empty():
    assert len(_lock_entries(_read("requirements-dev-lock.txt"))) >= 2


def test_every_workflow_pip_install_uses_require_hashes():
    files = sorted(WORKFLOWS.glob("*.y*ml"))
    assert files
    installs = 0
    for path in files:
        text = path.read_text(encoding="utf-8")
        installs += len(install_lines(text))
        assert unhashed_installs(text) == [], path.name
    assert installs >= 2, "expected the two installs in tests.yml"


def test_dependabot_pip_entry_waits_at_least_seven_days():
    days = pip_cooldown_days(_read(".github/dependabot.yml"))
    assert days is not None and days >= MIN_COOLDOWN_DAYS


def test_agents_and_dev_requirements_name_the_same_install_command():
    assert _read("requirements-dev.txt").count("Install with: " + INSTALL_COMMAND) == 1
    agents = _read("AGENTS.md")
    assert agents.count(INSTALL_COMMAND) == 2  # Linux/macOS and Windows blocks
    assert "python -m pip install -r requirements-dev.txt" not in agents
    assert INSTALL_COMMAND in _read(".github/workflows/tests.yml")


# ---- negative cases: each check must be able to fail ------------------------

H1 = "--hash=sha256:" + "a" * 64
DEV = "pytest==9.2.0\nPillow==13.0.0\n"
GOOD_LOCK = f"colorama==0.4.6 \\\n    {H1}\npillow==13.0.0 \\\n    {H1}\npytest==9.2.0 \\\n    {H1} \\\n    {H1}\n"


def test_negative_a_good_lock_has_no_problems():
    assert lock_problems(DEV, GOOD_LOCK) == []


def test_negative_lock_without_colorama_is_reported():
    lock = GOOD_LOCK.replace(f"colorama==0.4.6 \\\n    {H1}\n", "")
    assert "colorama" not in lock
    assert any(p.startswith("colorama is not in the lock") and "Linux" in p
               for p in lock_problems(DEV, lock))


def test_negative_missing_hash_is_reported():
    lock = f"pillow==13.0.0 \\\n    {H1}\npytest==9.2.0\n"
    assert "pytest has no hash" in lock_problems(DEV, lock)


def test_negative_cut_hash_is_reported():
    lock = GOOD_LOCK.replace("a" * 64, "a" * 63, 1)
    assert any("malformed hash" in p for p in lock_problems(DEV, lock))


def test_negative_different_version_is_reported():
    lock = GOOD_LOCK.replace("pytest==9.2.0", "pytest==9.1.0")
    assert "pytest: dev file says 9.2.0, lock says 9.1.0" in lock_problems(DEV, lock)


def test_negative_package_missing_from_lock_is_reported():
    lock = f"pillow==13.0.0 \\\n    {H1}\n"
    assert "pytest is in requirements-dev.txt but not in the lock" in lock_problems(DEV, lock)


def test_negative_unpinned_lock_entry_is_reported():
    lock = GOOD_LOCK + f"six>=1.0 \\\n    {H1}\n"
    assert "six is not pinned with ==" in lock_problems(DEV, lock)


def test_negative_plain_pip_install_is_reported():
    text = "      - run: python -m pip install -r requirements-dev.txt\n"
    assert unhashed_installs(text) == [text.strip()]
    ok = "      - run: python -m pip install --require-hashes -r requirements-dev-lock.txt\n"
    assert unhashed_installs(ok) == []


def test_negative_other_pip_install_spellings_are_reported():
    for cmd in ("pip3 install x", "python -m pip --no-cache-dir install x", "pip  install x"):
        text = f"      - run: {cmd}\n"
        assert unhashed_installs(text) == [text.strip()], cmd


def test_negative_non_installs_are_not_reported():
    for text in ("      - run: python -m pip check\n",
                 "      - name: Install pinned dependencies\n",
                 "      # python -m pip install x\n"):
        assert install_lines(text) == [], text


def test_negative_pip_entry_without_cooldown_is_reported():
    text = ('updates:\n  - package-ecosystem: "pip"\n    directory: "/"\n'
            '    open-pull-requests-limit: 2\n')
    assert pip_cooldown_days(text) is None


def test_negative_cooldown_under_another_ecosystem_does_not_count():
    text = ('updates:\n  - package-ecosystem: "pip"\n    directory: "/"\n'
            '  - package-ecosystem: "gradle"\n    directory: "/android"\n'
            '    cooldown:\n      default-days: 7\n')
    assert pip_cooldown_days(text) is None


def test_negative_a_short_cooldown_is_below_the_minimum():
    text = ('updates:\n  - package-ecosystem: "pip"\n    directory: "/"\n'
            '    cooldown:\n      default-days: 3\n')
    assert pip_cooldown_days(text) == 3 < MIN_COOLDOWN_DAYS

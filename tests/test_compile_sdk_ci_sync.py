"""SEC-25 guard: compileSdk in build.gradle.kts and the platform every CI job installs cannot drift.

The app compiles against one platform (compileSdk, with a minor API level when it is not x.0).
Each CI job installs that platform by hand with sdkmanager. If the two disagree, the job fails
late (":app:checkDebugAarMetadata", or a missing platform) instead of at review time. This test
reads the compileSdk from android/app/build.gradle.kts and requires every sdkmanager "platforms;"
line in .github/workflows to name exactly that platform, and at least the five known lines to exist.
"""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = ROOT / "android" / "app" / "build.gradle.kts"
WORKFLOWS = ROOT / ".github" / "workflows"
EXPECTED_CI_LINES = 5  # codeql 1, emulator-tests 1, tests 3

BLOCK = re.compile(
    r"compileSdk\s*\{\s*version\s*=\s*release\(\s*(\d+)\s*\)\s*(?:\{\s*minorApiLevel\s*=\s*(\d+)\s*\}\s*)?\}",
    re.S,
)
PLAIN = re.compile(r"^\s*compileSdk\s*=\s*(\d+)\s*$", re.M)
PLATFORM = re.compile(r'sdkmanager"\s+"platforms;(android-[0-9.]+[A-Za-z0-9._-]*)"')


def gradle_platform(text):
    """'android-37.2' for the compileSdk declared in the given build.gradle.kts text."""
    m = BLOCK.search(text)
    if m:
        return f"android-{m.group(1)}.{m.group(2) or 0}"
    m = PLAIN.search(text)
    assert m, "no compileSdk found in build.gradle.kts"
    return f"android-{m.group(1)}"


def ci_platforms(workflows):
    """[(file name, line number, platform)] for every sdkmanager platform line."""
    found = []
    for path in sorted(workflows.glob("*.yml")):
        for n, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            m = PLATFORM.search(line)
            if m:
                found.append((path.name, n, m.group(1)))
    return found


def mismatches(gradle_text, found):
    want = gradle_platform(gradle_text)
    return [f"{f}:{n} installs {p}, compileSdk is {want}" for f, n, p in found if p != want]


def test_every_ci_platform_matches_compile_sdk():
    found = ci_platforms(WORKFLOWS)
    assert len(found) >= EXPECTED_CI_LINES, f"expected {EXPECTED_CI_LINES} CI platform lines, found {found}"
    assert mismatches(GRADLE.read_text(encoding="utf-8"), found) == []


def test_compile_sdk_has_a_minor_level_pinned():
    # 37.0 cannot host Compose 1.13; the minor level must not silently fall back to x.0.
    assert gradle_platform(GRADLE.read_text(encoding="utf-8")) != "android-37.0"


def test_planted_ci_mismatch_is_caught():
    found = ci_platforms(WORKFLOWS)
    planted = found[:-1] + [(found[-1][0], found[-1][1], "android-37.0")]
    assert mismatches(GRADLE.read_text(encoding="utf-8"), planted) != []


def test_planted_gradle_mismatch_is_caught():
    text = GRADLE.read_text(encoding="utf-8")
    old = text.replace("minorApiLevel = 2", "minorApiLevel = 1")
    assert old != text
    assert mismatches(old, ci_platforms(WORKFLOWS)) != []


def test_plain_and_block_forms_parse():
    assert gradle_platform("compileSdk = 36") == "android-36"
    assert gradle_platform("compileSdk {\n version = release(37) {\n minorApiLevel = 2\n }\n}") == "android-37.2"
    assert gradle_platform("compileSdk { version = release(37) }") == "android-37.0"

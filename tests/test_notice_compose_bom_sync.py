"""SEC-25 guard: the Compose BOM version in NOTICE equals both compose-bom lines in build.gradle.kts.

NOTICE is bundled into the APK (copyNoticeAsset) and shown in the licences screen, so a stale
BOM version there is a wrong statement shipped to users. The two Gradle lines (implementation and
androidTestImplementation) must also agree with each other. A missing match is a failure.
"""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = ROOT / "android" / "app" / "build.gradle.kts"
NOTICE = ROOT / "NOTICE"

GRADLE_BOM = re.compile(r'platform\("androidx\.compose:compose-bom:([^"]+)"\)')
NOTICE_BOM = re.compile(r"androidx\.compose:compose-bom:([0-9][0-9A-Za-z.\-]*)")


def gradle_versions(text):
    return GRADLE_BOM.findall(text)


def notice_versions(text):
    return NOTICE_BOM.findall(text)


def problems(gradle_text, notice_text):
    g = gradle_versions(gradle_text)
    n = notice_versions(notice_text)
    out = []
    if len(g) != 2:
        out.append(f"expected 2 compose-bom lines in build.gradle.kts, found {len(g)}")
    if len(n) != 1:
        out.append(f"expected 1 compose-bom mention in NOTICE, found {len(n)}")
    if len(set(g)) > 1:
        out.append(f"gradle compose-bom lines disagree: {g}")
    if g and n and set(n) != set(g):
        out.append(f"NOTICE names {n}, build.gradle.kts names {g}")
    return out


def test_notice_and_gradle_bom_agree():
    assert problems(GRADLE.read_text(encoding="utf-8"), NOTICE.read_text(encoding="utf-8")) == []


def test_planted_stale_notice_is_caught():
    g = GRADLE.read_text(encoding="utf-8")
    n = NOTICE.read_text(encoding="utf-8")
    stale = n.replace(gradle_versions(g)[0], "2026.06.01")
    assert any("NOTICE names" in p for p in problems(g, stale))


def test_planted_gradle_disagreement_is_caught():
    g = GRADLE.read_text(encoding="utf-8")
    n = NOTICE.read_text(encoding="utf-8")
    v = gradle_versions(g)[0]
    bad = g.replace(f"compose-bom:{v}", "compose-bom:2026.06.01", 1)
    assert any("disagree" in p for p in problems(bad, n))


def test_missing_match_fails_not_skips():
    g = GRADLE.read_text(encoding="utf-8")
    assert problems(g, "no bom here") != []
    assert problems("no bom here", NOTICE.read_text(encoding="utf-8")) != []

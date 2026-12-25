# Agent instructions for Chat Mail Sync

Read this file first. It applies to any coding agent (Codex, Cursor, GitHub
Copilot's coding agent, Claude Code and others).

## What this project is

Chat Mail Sync is an Android app (application id `com.chatmailsync.app`) that
files exported WhatsApp chats into the user's own mailbox over IMAP APPEND.

- The app is written in Kotlin and lives under `android/`, in two Gradle modules:
  - `:app` is the Android application (Compose UI, WorkManager, the Android
    KeyStore secret store).
  - `:core` is plain Kotlin/JVM with no Android dependency: parser, state
    database, MIME and HTML rendering, IMAP transport. `:app` depends on it.
- The Python code in `src/` is a **frozen reference implementation**. It no
  longer ships in the app. It is kept for the golden fixtures
  (`android/core/src/test/resources/golden/`) and the pytest suite in `tests/`,
  which prove the Kotlin code behaves the same way.
- **Fixes go in Kotlin only (D38).** Do not edit `src/*.py`, comments included.
  The Python test tooling (`tests/`, `tools/`, CI) may still change.

## Toolchain (as pinned in the repo)

| Part | Version | Where it is set |
|---|---|---|
| Gradle | 9.9.4 (use the wrapper, `android/gradlew` or `android/gradlew.bat`) | `android/gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle Plugin | 9.5.3 | `android/build.gradle.kts` |
| Kotlin | 2.4.21 (also the Compose compiler plugin and `kotlin("jvm")` for `:core`) | `android/build.gradle.kts` |
| JDK | 17 (Temurin in CI); `jvmTarget` and source/target compatibility are 17 | `android/app/build.gradle.kts`, `android/core/build.gradle.kts` |
| Android SDK | `compileSdk` 37.2 (install platform `android-37.2`), `targetSdk` 36, `minSdk` 30 | `android/app/build.gradle.kts` |
| ABI | `arm64-v8a` only (the CI emulator job passes `-PciEmulatorAbi=x86_64`) | `android/app/build.gradle.kts` |
| Python (tests only) | 3.13 | `.github/workflows/tests.yml` |

Set `JAVA_HOME` to a JDK 17 and `ANDROID_HOME` to your SDK before running Gradle.
Do not use `jvmToolchain`: it makes Gradle download a JDK.

Dependencies are checksum-verified in `android/gradle/verification-metadata.xml`
(SEC-11). Any dependency or plugin change must regenerate that file, or the
build fails on the new artifact. The commands are in `docs/RELEASING.md`.

Python dependencies are installed from the hash-pinned `requirements-lock.txt`, and the test
tools from the hash-pinned `requirements-dev-lock.txt`.

## Build and test (matches CI)

CI is `.github/workflows/tests.yml` (Python tests, golden fixtures, Kotlin format on changed lines, Kotlin unit
tests, Android lint, the unsigned release build) and `.github/workflows/emulator-tests.yml` (instrumented tests on API 30
and API 34). Run the first set locally before every push.

GitHub's rule for main asks for ten checks by name:

- `Analyze (java-kotlin)`
- `Analyze (python)`
- `Android emulator tests (API 30)`
- `Android emulator tests (API 34)`
- `Android lint`
- `Android unit tests (Kotlin)`
- `CodeQL`
- `Kotlin format (changed lines)`
- `Linux (3.13, matches Chaquopy)`
- `Release build (unsigned, R8)`

CodeQL (`.github/workflows/codeql.yml`) is part of CI too. Its check "CodeQL" comes from GitHub's code scanning, not from a job.

Linux or macOS:

```
# Python: use a venv on Python 3.13
python -m pip install --require-hashes -r requirements-lock.txt
python -m pip install --require-hashes -r requirements-dev-lock.txt
python -m pip check
python -m pytest tests -q -rs --strict-markers

# Golden fixtures must be current (this regenerates them into a temp dir and compares)
PYTHONPATH=. python tools/generate_kotlin_core_golden_fixtures.py --out "${TMPDIR:-/tmp}/golden"
python tools/check_golden_fixtures.py "${TMPDIR:-/tmp}/golden" android/core/src/test/resources/golden

# Kotlin format on the lines you changed (ktlint 1.8.0; commit first, it diffs against origin/main)
# Download it once from https://github.com/ktlint/ktlint/releases/download/1.8.0/ktlint
# and check its SHA-256 is a3fd620207d5c40da6ca789b95e7f823c54e854b7fade7f613e91096a3706d75
python tools/ktlint_changed_lines.py --ktlint /path/to/ktlint --event local

# Kotlin unit tests
cd android
./gradlew :app:testDebugUnitTest :core:test --no-daemon --stacktrace

# Android lint against the baseline (a NEW warning or error fails)
./gradlew :app:lintDebug --no-daemon --stacktrace

# The release variant builds unsigned with R8 (no keystore needed)
./gradlew :app:assembleRelease --no-daemon --stacktrace

# Instrumented tests (needs a running emulator; CI uses x86_64)
./gradlew :app:connectedDebugAndroidTest -PciEmulatorAbi=x86_64 --console=plain
```

Windows (PowerShell):

```
python -m pip install --require-hashes -r requirements-lock.txt
python -m pip install --require-hashes -r requirements-dev-lock.txt
python -m pip check
python -m pytest tests -q -rs --strict-markers

$env:PYTHONPATH = "."
python tools\generate_kotlin_core_golden_fixtures.py --out "$env:TEMP\golden"
python tools\check_golden_fixtures.py "$env:TEMP\golden" android\core\src\test\resources\golden

python tools\ktlint_changed_lines.py --ktlint C:\path\to\ktlint --event local

cd android
.\gradlew.bat :app:testDebugUnitTest :core:test --no-daemon --stacktrace
.\gradlew.bat :app:lintDebug --no-daemon --stacktrace
.\gradlew.bat :app:assembleRelease --no-daemon --stacktrace
```

Notes:

- The ktlint check (job "Kotlin format (changed lines)") has no baseline: a
  finding fails only on a line your change added or changed. It does not catch a
  rule that reports an unchanged line because of a change next to it (for
  example the indentation of the following line, or a trailing comma after an
  appended argument). Settings are in `.editorconfig`; `tools/ktlint_changed_lines.py`
  is the filter and `tests/test_ktlint_changed_lines.py` tests it. Every CI run
  also executes `tools/ktlint_selftest.sh`, which proves with the real jar that an
  unchanged-line finding passes and a changed-line finding fails, so the job is
  never green over nothing.
- Run pytest on `tests/` explicitly. A bare `pytest` can collect vendored test
  files from build output.
- pytest exit codes: 1 means tests failed; 2 means the run was interrupted (this
  includes collection errors); 3 is an internal error; 4 is a usage error; 5
  means no tests were collected. Codes 2 to 5 are failures, never passes.
- CI also fails if JUnit reaches a shipped classpath (see
  `JunitTestOnlyGuardTest` below).
- A release APK builds with `./gradlew :app:assembleRelease` (from `android/`).
  Releases are described in `docs/RELEASING.md`.

## House rules

1. **Kotlin sources use `\uXXXX` escapes** for any non-ASCII or invisible
   character, never the literal character, and never a literal control
   character. Keep Kotlin and `.kts` files ASCII.
2. **`.ps1` files are ASCII only.** Windows PowerShell 5.1 reads scripts in the
   system code page, so an em dash or curly quote breaks parsing.
3. **Fixes go in Kotlin only (D38).** `src/*.py` is frozen.
4. **Every fix ships with a negative test:** one that asserts the wrong
   behaviour does not happen, not only that the fixed path works.
5. **History files are read-only:** everything under `Completed/`, the dated
   `2026-*.md` files at the repository root, and past entries in `CHANGELOG.md`.
   Do not rewrite or tidy them.
6. **Stage files by explicit path.** Never `git add -A`, `git add .` or
   `git commit -a`.
7. **Never commit keystores or signing properties** (`*.jks`, `*.keystore`,
   `keystore.properties`).
8. **Never weaken, skip or delete a guard test to get a change through.** If a
   guard fails, the change is wrong or the guard needs a reviewed, explained
   update.
9. **Frozen identifiers stay unchanged.** They are bound to installed devices
   and store listings: the application id `com.chatmailsync.app`, the
   SharedPreferences file `chatmailsync_prefs`, the key alias
   `chatmailsync_imap_key`, the WorkManager unique work names and worker class
   names, and the CI job and check names. `FrozenIdentifiersTest` pins the
   app-side identifiers (application id, prefs file, key alias, Python root
   directory name, WorkManager names, worker classes, notification channel id and
   the `AppPrefs` keys). `tests/test_ci_check_names.py` pins the names of the CI
   checks. GitHub's rule for main asks for them by name: a renamed check never
   reports and every pull request then waits for ever, so a rename needs that
   rule changed in the same step, by the maintainer.
10. **The IMAP app password never goes into logs, exception messages,
    WorkManager `Data`, `rememberSaveable` or navigation arguments.** It lives
    only in `SecretStore` (Android KeyStore ciphertext) and is passed to the
    sync engine at call time.
11. **Branch off `origin/main` and open a pull request.** Never push to `main`.
12. **Never let the app download, change or delete a message.** The IMAP connection sends
    only these ten commands: `CAPABILITY`, `LOGIN`, `LIST`, `CREATE`,
    `SUBSCRIBE`, `RENAME`, `EXAMINE`, `UID SEARCH`, `APPEND` and `LOGOUT`.
    `EXAMINE` and `UID SEARCH` only look up the app's own Message-ID in the
    app's own folder. Do not add `SELECT`, `FETCH`, `STORE`, `EXPUNGE`, `COPY`
    or `MOVE`. A new command means changing `tests/test_imap_command_surface.py`
    and every text it checks, in the same PR.
13. **A failing placeholder beats a plausible guess.** Where a value or a
    wording is not known, write a marked TODO and a test that fails on it, never
    a guessed value or text that passes. A guess that passes hides the fact that
    nobody knew.
14. **A change to how chat exports are parsed needs a real export specimen
    first,** checked by the maintainer. Builders get made-up fixtures modelled
    on it, never the specimen itself. An assumption about a file layout, written
    down, gives a parser that passes its own tests and fails on the real file.
15. **CI is never green over zero tests:** no `continue-on-error` on a test
    step, and a run that collects no tests fails. Otherwise a test file that
    breaks at collection can leave CI reporting success with nothing run. The
    one exception is the first emulator attempt in `emulator-tests.yml`: it is
    retried only when the emulator never booted, and a test failure after boot
    still fails the job.
16. **Test data is made up.** Chat exports, names, phone numbers, email
    addresses and media in fixtures are written by hand or generated, never
    copied or adapted from a real export. The repo is public and its history is
    permanent, so whatever is in a fixture is published for good.
17. **Tests leave nothing behind,** in the repo or the system temp folder.
    pytest's own `tmp_path` folders are the exception; pytest prunes them
    itself. A test that writes into the tree can change what ships.
18. **CI jobs get read-only repo permission, and every action is pinned to a
    full commit SHA** with its version in a comment. The one exception is the
    job in `codeql.yml`, which grants `security-events: write` so CodeQL can
    upload its results. A pinned action runs the code that was reviewed, not
    whatever a moved tag points to later, and a test job cannot change the repo.
    `test_workflow_actions_pinned.py` checks the SHA pins.
19. **Everything the app ships is free software that GPL-3.0 can include:**
    nothing proprietary, and nothing under a licence GPL-3.0 cannot take, such
    as EPL-1.0. A tool or CI action that needs anyone to accept terms needs the
    maintainer's word first. Test-only dependencies may use other free licences
    (JUnit is EPL-1.0; `JunitTestOnlyGuardTest.kt` keeps it off shipped
    classpaths). The app is GPL-3.0, and F-Droid takes free software only.
20. **One small PR per tracker item, one commit, titled `ID: what changed`.**
    The body says what changed, the tests, and any deviation from the brief. A
    small PR is reviewed in one sitting and reverted cleanly, and one commit
    gives one squash line per item.
21. **Merges are squash merges, on the maintainer's go.** Each step runs alone
    and is checked, never chained, and is pinned to the head SHA that was
    reviewed. No `--auto` and no `--delete-branch`. Main's CI is watched to
    green before the next merge. GitHub enforces a part of this: main takes only
    a squash merge of a pull request with all ten checks green, and nobody can
    move or delete main or a `v*` tag. That is a net, not the check: GitHub
    counts a skipped or neutral check as passed, and a pull request may be behind
    main. So look at all ten by name before each merge. `--auto` would merge
    without the maintainer's go at that moment, and a chained step can still
    merge a pull request after an earlier step has failed.
22. **Never rewrite history, push or delete a tag, or delete a release, without
    the maintainer's word.** History and tags are what a regression is traced
    back to, and F-Droid's update check reads the tags: a tag newer than the
    F-Droid recipe fails the checks on the app's F-Droid merge request.
23. **Before proposing a new capability, check that it does not already exist,**
    often inline somewhere else. A missing screen is not a missing feature.
24. **Before raising a break risk, or claiming that something does not exist,
    trace the data flow and count.** Say "checked: N affected" or "not checked:
    needs X". A risk stated without evidence steers a decision as much as a real
    one.
25. **Never work around a permission denial;** stop and say what was refused. A
    denial is the maintainer's decision at that moment, and a workaround
    overrides it without their knowing.
26. **A build brief has five parts:** the approval (the item, and what is not
    approved), the rules that apply, numbered steps, constraints (worktree,
    scratch folder, read-only areas, test data) and the hand-back format. A
    hand-back gives each step with its proof, the negative tests failing on the
    old code, CI by check name, every deviation, anything odd with red flags
    first, what was not done, short commit SHAs and the PR link. A builder can
    then start without the planning conversation, and a claim that comes with
    its proof is not checked twice.
27. **Public text says what the app really does.** A change to what the app
    sends, stores or reads updates the privacy policy (app and site), the Help
    and FAQ, the README and the site in the same PR, and a guard test ties the
    text to the code where it can, as `test_imap_command_surface.py` does for
    rule 12. The privacy policy once listed fewer mail commands than the app
    sent.

## Guard tests that enforce these rules today

Kotlin, `:app` (`android/app/src/test/java/com/chatmailsync/app/`):

- `FrozenIdentifiersTest.kt`: pins the application id, prefs file, key alias,
  WorkManager names, worker classes, notification channel id and stored key
  names by reading the source text.
- `PasswordAtRestGuardTest.kt`: the password rests only as `SecretStore`
  ciphertext and never travels in WorkManager `Data` or a work result.
- `CutoverGuardsTest.kt`: no app source starts Python at run time, and the
  worker does not leak the password.
- `NoEmbeddedPythonGuardTest.kt`: the Chaquopy plugin, its repository and a
  `chaquopy { }` block must not return to the Gradle build files.
- `JunitTestOnlyGuardTest.kt`: `junit:junit` (EPL-1.0) stays on test classpaths
  and never reaches a shipped configuration.
- `RouteCoverageGuardTest.kt`: every registered route has a smoke test that
  opens it, and no smoke test names a route that no longer exists.
- `CsvExportGuardTest.kt`: the chats CSV export neutralises spreadsheet
  formulas and clears old exports.
- `JvmTmpDirGuardTest.kt`: the test JVM's temp directory is inside the module's
  build folder, so test runs leave nothing in the OS temp folder.
- `AppSourceHygieneTest.kt`: the `:core` hygiene rules for `:app`: no raw
  invisible or control character in `main`, `test`, `androidTest` or the Gradle
  `.kts` files, and no `%d` format without a Locale in `main`.
- `LogLinesSecretGuardTest.kt`: no log message is built from a secret-named
  identifier (every `Log` call and callback producer; a new forwarding `Log`
  call needs review), and a marker password never reaches a connection-check,
  cleanup or link-answer log line.

Kotlin, `:core` (`android/core/src/test/kotlin/com/chatmailsync/core/`):

- `mail/SourceHygieneTest.kt`: no invisible or control Unicode characters typed
  literally in Kotlin sources; use `\uXXXX` escapes.
- `mail/SecretScrubTest.kt`: the password never survives in an error message,
  raw or IMAP-quoted.
- `mail/DiagLogSecretTest.kt`: a marker password that the server echoes in
  every reply (login, append, the duplicate lookup) never reaches a diagnostic
  line or an error message.
- `mail/ExportStreamsGuardTest.kt`: the backup export streams the database into
  the zip and never reads a whole database file into memory.
- `JvmTmpDirGuardTest.kt`: the same temp-directory rule for `:core` tests.
- The `*GoldenParityTest.kt` classes in `mail/` compare the Kotlin code with
  golden files produced by the Python reference.

Python (`tests/`):

- `test_no_owner_surname.py`: the maintainer's real surname must not appear in
  sample data (history files are excluded; `README.md` and `docs/RELEASING.md`
  are scanned with a short allow list of repo URLs, the site domain and the
  Obtainium link).
- `test_no_pii.py` (PRIV-07): no tracked text file may hold an email or phone number outside a short
  allow list, or a name, email or number whose keyed hash (HMAC-SHA256) is in `tests/pii_hashes.txt`.
  It needs the env var `PII_HASH_KEY` (CI passes the secret of that name) and fails, never skips,
  without it; for a local run set it to any value. Failure messages give file:line and the kind only.
  The owner adds a value with `python tools/pii_hash.py --key-file <keyfile>` and pastes the printed
  hex into `tests/pii_hashes.txt`. A new placeholder address or number goes on the allow list in the test.
- `test_src_py_frozen.py`: `src/*.py` is frozen (D38); the SHA-256 of each of
  the 13 files is pinned, and a changed, added or removed file fails. Fixes go
  in Kotlin.
- `test_gitattributes_line_endings.py`: golden fixtures and `*.eml` stay exempt
  from line-ending conversion, so byte-for-byte comparisons hold.
- `test_changelog_for_version_code.py`: every `versionCode` has a store
  changelog file, `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
- `test_workflow_actions_pinned.py`: every `uses:` in `.github/workflows` is
  pinned to a full commit SHA.
- `test_check_golden_fixtures.py` and `test_media_golden_mime_pinned.py`: the
  golden-fixture checker never writes into the tree it checks, and the media
  golden does not depend on the machine's MIME table.
- `test_faq_parity.py`, `test_privacy_parity.py` and `test_help_docs_guard.py`:
  the in-app Help and privacy text, the user guide, the site and the README stay
  in step and free of statements already found to be wrong.
- `test_imap_command_surface.py`: the IMAP commands the Kotlin code can send
  equal the documented list of ten, and the privacy policy (app and site), the
  help, the user guide, the README and rule 12 above list exactly those.
- `test_dev_requirements.py`: `requirements-dev.txt` declares what the dev
  tools import.
- `test_dev_lock.py`: `requirements-dev-lock.txt` holds every package of
  `requirements-dev.txt` (and its dependencies, colorama included) pinned with
  SHA-256 hashes; every `pip install` in a workflow and the documented install
  command use `--require-hashes`; Dependabot waits 7 days before taking a new
  pip version.
- `test_state_kotlin_fixture.py` and `test_migration_kotlin_bundle.py`: files
  written by the Kotlin code are readable by the Python reference.
- `test_ktlint_changed_lines.py`: the ktlint filter fails on a changed line and
  passes on an unchanged one (new file, rename, two hunks, CRLF, base choice).
- `test_ci_check_names.py`: the three workflows give exactly the ten check names
  GitHub's rule for main asks for (nine from jobs, plus CodeQL from code
  scanning), the list in "Build and test" says the same, no workflow filters
  `pull_request`, and no job has a job-level `if:` or `needs:`.

CI steps in `.github/workflows/`:

- `tests.yml`: "Golden fixtures are current" regenerates every golden file and
  fails on any difference; "Fail if JUnit reaches a shipped classpath" checks
  the resolved release classpaths.
- `codeql.yml`: a step fails the build if the APK embeds a Python runtime.

## What ids like BUG-24, SEC-11 or D38 mean

Ids such as `BUG-24`, `SEC-11`, `UX-12`, `KT-13` and `D38` in code comments,
tests, docs and `CHANGELOG.md` refer to the maintainer's private tracker and
decision log. They are kept as history: they say why something is the way it is.
You cannot resolve them and should not try. Do not renumber or invent ids; when
you add a comment, describe the reason in words.

## Changelog and releases

- `CHANGELOG.md` gets one entry per `versionCode`, and every `versionCode` also
  needs `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`
  (`test_changelog_for_version_code.py` enforces the second). Only a change that
  bumps the version touches either file.
- The release process, store notes and the checks before and after a release are
  in `docs/RELEASING.md`.

## Other places to look

- `README.md`: what the app does and where to get it.
- `docs/user-guide.md`: the user-facing guide (kept in step with the in-app Help).
- `docs/RELEASING.md`: how a release is made.
- `Completed/` and the dated `2026-*.md` files: design history. Read-only.

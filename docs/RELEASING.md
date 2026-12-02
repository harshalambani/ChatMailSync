# Releasing Chat Mail Sync

This is the current release process (app version 3.0.7 at the time of writing).
Store uploads need a human at each console, and the signing key must never travel
through CI, so most of this is a checklist rather than automation. Commands are
given for Linux or macOS (bash) and for Windows (PowerShell). Run Gradle from the
`android/` folder; use `./gradlew` on Linux or macOS and `.\gradlew.bat` on Windows.

## The two one-way doors

Read these before anything else. Neither is recoverable.

1. **The release keystore can never be replaced.** Every store that carries the
   app pins the signing certificate, and Android Developer Verification binds the
   package name to that key. Lose the keystore and the app cannot be updated
   anywhere. The only way forward would be a new `applicationId`, a new listing
   and zero users. The keystore (`android/app/release.jks`) and
   `android/keystore.properties` are git-ignored; keep an offline backup
   somewhere other than the build machine. Never commit either, and never print
   their contents.
2. **`versionCode` only ever goes up.** Stores reject an upload whose
   `versionCode` is not greater than the published one, and Google Play burns a
   code for good once a bundle carrying it has been uploaded, even if that
   release is discarded. Never edit `versionCode` downwards to "redo" a release;
   burn the number and move on.

## 1. Prepare the release

- [ ] The working tree is clean, you are on `main`, and everything intended is
      merged.
- [ ] Bump `versionCode` **and** `versionName` in `android/app/build.gradle.kts`.
- [ ] Add the `CHANGELOG.md` entry for the new version: one entry per
      `versionCode`, newest first, with the release date.
- [ ] Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`
      (F-Droid and the stores read it; `tests/test_changelog_for_version_code.py`
      fails without it).
- [ ] `NOTICE` has LF line endings. A CRLF working copy changes the APK, so it
      would differ from a Linux build:
      `git ls-files --eol NOTICE` must show `w/lf`.
- [ ] Python tests green, from a Python 3.13 venv:

      ```
      python -m pytest tests -q -rs --strict-markers
      ```

- [ ] Kotlin unit tests green:

      ```
      cd android
      ./gradlew :app:testDebugUnitTest :core:test --no-daemon --stacktrace
      ```

      (PowerShell: `.\gradlew.bat ...`). The emulator tests run in CI on every
      pull request.

### Release gates

All three must be done before the tag is pushed.

- [ ] **PII scan of the diff since the last tag.** Review everything that goes
      out in this release for personal data, secrets, local paths and real names:

      ```
      git diff <last-tag>..main
      git log <last-tag>..main
      ```

      Check the diff itself, and the new files in it. Also review the commit
      messages from `git log`, and the descriptions of the pull requests merged
      since the last tag. Fix anything found in a
      pull request that is merged before the release.
- [ ] **F-Droid readiness, before the release.** The app must still build the way
      F-Droid builds it: from a fresh clone, with no keystore, on Linux. That is
      the reproducible-build check in step 3. The tagged commit must contain
      everything F-Droid reads from the repository: the changelog file for the
      new `versionCode`, and any changed listing text or screenshots under
      `fastlane/metadata/android/en-US/`. Listing images come from the built
      commit, so a changed image has to be in the tagged commit.
- [ ] **Help and FAQ catch-up.** For every user-facing change since the last
      release, the in-app Help (`HelpScreen.kt`) and the user guide
      (`docs/user-guide.md`) say the same true thing.
      `tests/test_faq_parity.py` and `tests/test_help_docs_guard.py` cover part
      of this; a person must check the rest. Any gap becomes its own pull
      request, merged first.

### After a Gradle dependency change

`android/gradle/verification-metadata.xml` holds a SHA-256 for every artifact
Gradle resolves, and the build fails on any artifact it does not list. After a
bump (or a Dependabot Gradle pull request), regenerate it from `android/`:

```
./gradlew --write-verification-metadata sha256 assembleDebug assembleRelease :app:testDebugUnitTest :core:test :app:assembleDebugAndroidTest
./gradlew --write-verification-metadata sha256 :app:lintDebug :app:lintRelease -x :app:generateDebugAndroidTestLintModel
```

Review the diff: only the bumped artifacts should change. Windows writes only the
Windows `aapt2` jar, so if `aapt2` changed, add the `-linux.jar` entry by hand
from the `.sha256` file beside it on Google Maven (`dl.google.com`).

## 2. Build the signed release

With `android/keystore.properties` and the keystore in place:

```
cd android
./gradlew :app:assembleRelease --console=plain
```

The APK is `android/app/build/outputs/apk/release/app-release.apk`. Without
`keystore.properties` the same command produces an **unsigned** APK, which is
what F-Droid builds. For Google Play also build the bundle with
`./gradlew :app:bundleRelease` (output under
`android/app/build/outputs/bundle/release/`).

Confirm what you built, rather than what you meant to build. `aapt2` ships in the
Android SDK build-tools (use `aapt2`, not `aapt`, which can print nothing):

```
# Linux or macOS
"$ANDROID_HOME/build-tools/<version>/aapt2" dump badging android/app/build/outputs/apk/release/app-release.apk

# Windows (PowerShell)
& "$env:ANDROID_HOME\build-tools\<version>\aapt2.exe" dump badging android\app\build\outputs\apk\release\app-release.apk
```

Check the package name, `versionCode` and `versionName`. Check the signer with
`apksigner verify --print-certs <apk>` from the same build-tools folder.

## 3. Reproducible-build check

F-Droid rebuilds the app from source and compares it with the signed APK, so
verify that before uploading anywhere. On Linux (Windows users: WSL), from a
**fresh clone of the commit to be tagged**, with LF line endings and no keystore:

```
git clone <repository-url> reprocheck
cd reprocheck
git checkout <release-commit>
cd android
./gradlew :app:assembleRelease --console=plain
cd ..
apksigcopier compare <signed-apk> --unsigned android/app/build/outputs/apk/release/app-release-unsigned.apk
```

No output and exit code 0 means the release is reproducible. Anything else means
the build is not byte-for-byte what F-Droid will build: find out why before going on.

## 4. Tag and publish on GitHub

```
git tag vX.Y.Z
git push origin vX.Y.Z
gh release create vX.Y.Z <signed-apk> --title "vX.Y.Z" --notes-file <notes.md>
```

Use `--notes-file` for the release notes. The GitHub release is the whole release
for **Obtainium** users: it reads the releases page directly and needs nothing
further.

## 5. Stores

Every store below is a manual push. None of them watch GitHub. Upload the same
signed build everywhere: same package, same key, higher `versionCode`.

### Xiaomi GetApps

Console: <https://global.developer.mi.com>. Listing:
<https://global.app.mi.com/details?id=com.chatmailsync.app>.

- [ ] Upload the signed APK.
- [ ] Update the release notes (the box is limited to 500 characters). If the
      store skipped versions, write one "New since X" text covering every
      changelog after the version it is live on.
- [ ] Submit for review. Auto-update is on, so passing review is what ships the
      release to installed users.

If the console asks again for signature verification, it supplies an *unsigned*
stub APK: sign that stub with the release key and hand it back under Xiaomi's
original filename.

### PhonePe Appstore (formerly Indus)

- [ ] Upload the signed APK in the developer console.
- [ ] The store needs a privacy-policy link reachable inside the app, not only on
      the listing; the app has one. Use the same "What's new" text as for GetApps.
- [ ] A build can be held pending review. Check the review state before assuming
      a replacement can go up.

### Google Play

The app is on a closed test for now.

- [ ] Choose the signing key before the first upload of a bundle. A bundle
      uploaded earlier makes the release fail, and discarding it does not free
      its version code. The app signing key must stay the same as the release
      signer.
- [ ] Upload the `.aab` to the closed-testing track and create the release with
      its notes.
- [ ] Review and publish the release for review.
- [ ] Screenshots: JPEG or 24-bit PNG without alpha, 320 to 3840 px, long side
      at most twice the short side.
- [ ] When production access is granted, this section needs rewriting before the
      first production upload (rollout percentage, countries, release notes every
      user sees, a stricter review).

### F-Droid

The app is **in review for inclusion**, not yet on F-Droid. Inclusion is a merge
request against the `fdroiddata` repository on GitLab
(<https://gitlab.com/fdroid/fdroiddata/-/merge_requests/54351>), file
`metadata/com.chatmailsync.app.yml`. Until it is merged, F-Droid users have no
route to the app.

- [ ] **Move the recipe when a tag is pushed.** The recipe holds the version, the
      code and the commit of each build entry, plus `CurrentVersion` and
      `CurrentVersionCode`. A tag newer than the recipe makes the `checkupdates`
      job fail on any new commit to the merge request, so plan the recipe move
      whenever a tag is pushed.
- [ ] `fdroid rewritemeta` is strict: list items use exactly two-space indents.
- [ ] **F-Droid readiness, after the release.** The merge request's pipeline is
      green on the new tag, and the rebuild still matches (step 3).

## 6. After the release

- [ ] Update `README.md` and `docs/index.html` if the set of places the app can
      be installed from has changed. They name the routes explicitly, and a stale
      install section is a support problem.
- [ ] Confirm each store shows the new version as live, and note any store still
      waiting on review.

## Android Developer Verification

From 30 September 2026 an app must be registered by a verified developer to be
installable on certified Android devices in Brazil, Indonesia, Singapore and
Thailand, expanding globally through 2027. This is Google's programme, not any
store's, and it reaches every channel, including sideloading via Obtainium.
Installs over ADB are exempt. Unregistered apps lose updates as well as new
installs; already-installed copies keep working.

`com.chatmailsync.app` is registered against the release key's certificate, so
nothing is needed per release. The registration binds the package name to that
key, which is a third reason the keystore can never be replaced. If a
proof-of-ownership APK is ever built again, delete its
`android/app/src/main/assets/adi-registration.properties` from the source tree
afterwards, or the token ships inside every later release build. A store console
may keep showing a stale "not registered" flag for some days after registration
completes.

# Changelog

This file was started with the 2.2.0 release. Earlier releases are described
by their own commits and tags (`git log`, `git tag -l`) and by the per-release
notes in `fastlane/metadata/android/en-US/changelogs/`.

## 3.0.10

Released 2026-12-27 (versionCode 56). This release fixes messages that were lost, dated wrongly or sent twice: exports with US-style dates are read correctly, ordinary messages that mention one of WhatsApp's own notes are kept, and two exports of one chat in the queue no longer send anything twice.

- BUG-35: the app now works out from the whole export whether it writes the day or the month first, not from the first 50 messages. Exports with US-style dates no longer lose messages or file them under a wrong date. If some dates cannot be read, the app says how many, sends the rest and keeps the export under "Cannot be read". A chat that an older version filed with day and month exchanged is recognised, so it is not sent again; emails already in the mailbox keep their date (#280).
- BUG-36: a message is left out only when it is exactly one of WhatsApp's own notes. Ordinary messages that mention a deleted message or a missed call are filed, and so is a caption under a photo that is no longer in the export. Messages that older versions left out come up once under "Add missing messages?" (#282).
- BUG-40: two exports of the same chat in the queue no longer send the messages they share twice (#276).
- BUG-41: the watched folder no longer skips or deletes a newer export of a chat while an older one with the same file name still waits in the queue (#275).
- BUG-42: a new contact who sent the same greeting as another chat is no longer taken for a renamed chat (#279).
- BUG-38: chats whose names differ only in emoji, in non-Latin letters or in a year are kept apart (#271).
- BUG-34: "Delete from list" waits for a running sync, like Reset (#272).
- BUG-33: Home and Settings show the saved mail account, not one that was only typed (#273).
- BUG-32: the Sync log says where an export without messages went (#265).
- SEC-29: when you change the mail provider, server or address, the app asks for the app password again and never sends the old one to the new server (#266).
- SEC-30: a damaged or edited backup can no longer upset the marks of a chat, deleting a chat removes everything the app kept about it, and Cancel stops at once during a reconnect (#268, #269).
- BUG-37: Help and the user guide say honestly which exports the app can read (Android, and in which languages), and the app says so when photos or files in an export cannot be linked to a message (#283).
- BUG-43: exports made with WhatsApp in German, Portuguese (Brazil) or English (Canada) are read, with their photos and files (#286). An export in which many dates cannot be true (before 2009, or more than a year ahead) is refused and kept instead of being filed under wrong dates (#285).
- UX-21: the result says when every message of an export is accounted for (#284).
- UX-22: "Add missing messages?" is surer: a photo you deleted from the phone, or a deleted message, no longer makes the app unsure about other messages, and "Add them" is grey while it would add nothing (#287).
- SEC-33: a damaged backup can no longer stop the chat list or a sync, or make the app send messages again; a restore says how many damaged entries it left out. A cut-off date with a one-digit month or day, or typed in non-Latin digits, now holds back exactly the messages before that day (#288).
- BUG-47: a backup that remembers an export the app could not read can be restored on a new phone. In earlier versions that restore was refused (#288, #291).
- BUG-39: Preview reads the export in the background, so a large one no longer freezes the screen (#289).
- UX-23: the folder hints say that Android refuses the Downloads folder itself and suggest a folder inside it (#278).
- UX-24: your name and the connection dot in the header are readable in the dark theme (#277).
- UX-20: menu paths in the app are written with ->, as in Help (#261).
- PRIV-08: the privacy policy, the README and the user guide list everything the app keeps (#264).
- SEC-25, SEC-31, QA-13, QA-14 and the Gradle wrapper 9.9.4: toolchain, locked test packages and CI checks. Nothing changes for users (#262, #263, #267, #270, #274).

## 3.0.9

Released 2026-12-23 (versionCode 55). The app now asks before adding older messages it never filed, says when the watched folder can no longer be read, shows when the next automatic check is due and when it last ran, and can reset all chats in one step. A resumed run no longer sends messages twice, and the email size limit is the same on every run. The rest is checks, documentation and toolchain updates.

- UX-19: when an export holds older messages the app never filed (from before the archive starts, or missing in between), the app now asks once per chat, "Add missing messages?", instead of skipping them silently. It shows the two counts and an unticked box for any that may already be filed with different wording. "Add them", "No, skip" and "Ask me later" do what they say; "No, skip" is remembered and can be undone from the chat page ("Skipped older messages"). New messages still go out as before, and nothing older is sent before you answer. A background check posts the "waiting for your answer" notice for this question too, and Help and the user guide explain it (#247 and #249).
- UX-19: crash recovery of an interrupted run now decides exactly as a fresh sync of the same file would, so it no longer re-sends older messages nobody approved (#247).
- BUG-31: after an interrupted run is resumed, the rest of the sync plans each file again, so a resume that failed partway no longer makes the same sync send those messages a second time (#248).
- BUG-30: when the watched folder is gone, or Android no longer lets the app read it, the check now fails with a clear message instead of saying nothing is new. A quiet notification tells you once, and "Check and sync" shows the same sentence. Pick the folder again in Settings -> Advanced -> Watched folder (#243).
- UX-17: Settings -> Advanced -> Check interval shows when the next automatic check is due ("next check around 14:30") and a "Last checked" line (#244).
- UX-18: "Reset all chats..." in the Chats menu resets every chat in one step. It asks you to type RESET when mail is already archived. It and the per-chat Reset are off while a sync is running (#245).
- BUG-27: the email size limit is now the smaller of the server's advertised limit and the provider's, read after connecting, so one day of messages is packed the same way on every run (#257).
- DOC-07: Help and the user guide now explain the lost-folder notice, the check times and Reset all chats (#258).
- REL-3.0.9: the lost-folder notice writes the path as "Settings -> Advanced -> Watched folder", like Help, instead of "Settings > Advanced > Watched folder".
- PRIV-07: a new CI check keeps credentials and personal data out of the repository. Nothing changes for users (#242).
- QA-08, QA-09, QA-12: CI retries a refused library download, retries the emulator job once on a download failure, and waits up to 600 s and retries when Maven Central rate-limits. Nothing changes for users (#246, #250, #254, #255, #256).
- QA-10, QA-11: two UI tests remove the chats they seed. Nothing changes for users (#252, #253).
- Toolchain: the codeql-action group updated (#251). Nothing changes for users.

## 3.0.8

Released 2026-12-10 (versionCode 54). Settings is reordered with a new Troubleshooting screen, the Settings paths in Help are taps, a new export saved under an earlier file name is picked up, and Sync progress shows an overall line. The privacy policy and Help now list all ten mail commands the app sends; everything else is checks, documentation and toolchain updates.

- PRIV-06: the privacy screen, the privacy page, the Help answer, the user guide, the README and the site front page said the app uses four mail commands (LIST, CREATE, SUBSCRIBE, APPEND). It sends ten: CAPABILITY, LOGIN, LIST, CREATE, SUBSCRIBE, RENAME, EXAMINE, UID SEARCH, APPEND and LOGOUT, the same ten since 3.0.6. All of them now say so, and a new test fails if the code and those texts disagree (#229).
- PRIV-06: the store listing line now reads "It sends. It never reads, replies to or deletes your emails. The connection is one way by design." (#236).
- DOC-06: the site and README name every install route (GitHub releases, Xiaomi GetApps, PhonePe Appstore, Google Play closed test, F-Droid in review). The Help and user-guide answer on switching to the F-Droid build now starts by saying that build is not available yet. Stale comments about the old Python engine were corrected; no code changed (#215).
- UX-13: Settings is reordered: Advanced now sits right under Mail account, and Your messages moves down to just above Troubleshooting and Help (#239).
- UX-14: Test run, Test connection, Sync log and Run setup again move out of Advanced to a new Troubleshooting screen in Settings. They work as before (#239).
- UX-15: the Settings paths in Help answers (and the user guide) are written one way, Settings -> ..., and in Help each one is a tap that opens that screen (#239).
- BUG-29: a new export of a chat saved into the watched folder under the same name as an earlier one is now picked up; before, it was skipped and the check said No new files found. Files already imported are still not imported twice (#239).
- UX-16: the Sync progress screen has an overall line, "Overall: 849 / 3434 messages, chat 1 of 4", with the percent beside it; before, the percent sat beside the current chat's line and read as that chat's own. The notification and the collapsed bar are unchanged (#239). The store screenshots for Advanced, Help and Sync progress were retaken (#240).
- SEC-20: Android Gradle Plugin 9.5.2, Kotlin 2.4.21 for all three Kotlin plugins, and androidx.documentfile 1.1.0. Nothing changes for users (#214).
- SEC-21: CodeQL action 4.39.5 (init and analyze together), Android Gradle Plugin 9.5.3, and one Dependabot group for the toolchain. Nothing changes for users (#219).
- SEC-22: WorkManager 2.12.0 and Gradle 9.9.3, with the checksum file regenerated. Nothing changes for users (#222).
- SEC-23: setup-gradle 5.0.2, actions/cache 6.1.0, Robolectric 4.18.1 and sqlite-jdbc 3.54.1.0 for the build and tests; Dependabot skips setup-gradle 6. Nothing changes for users (#231).
- Two CI action bumps merged directly from Dependabot: upload-artifact 7.0.2 and setup-java 6.3.0. Nothing changes for users (#191, #192).
- QA-05: guard tests for hidden characters in the app sources, for any secret appearing in a log line, for the frozen src/*.py files, and for the owner's surname in the README and RELEASING. No production code changed. Nothing changes for users (#227).
- QA-06: Android lint against a baseline, and an unsigned R8 release build, now run in CI. Nothing changes for users (#228).
- QA-07: a Kotlin format check in CI that fails only on the lines a change touches, with no baseline file. Nothing changes for users (#230).
- DOC-04: AGENTS.md, a CLAUDE.md pointer, a rewritten README and RELEASING so any coding agent can work in the repo. Nothing changes for users (#213).
- DOC-05: AGENTS.md house rules 13 to 27. Nothing changes for users (#235).
- PRIV-05: the root .gitignore keeps local-only working folders and signing files out of git. Nothing changes for users (#212).

## 3.0.7

Released 2026-11-24 (versionCode 53). Three small fixes: a missing mail folder recovers, "Ask me later" survives a rotation, and a mid-minute export no longer drops a repeated message.

- BUG-28: a chat whose mail folder was missing on the server failed every run and never recovered. The app now creates the folder once and sends the email again; a definite refusal clears the email's pending upload record (#197).
- UX-12: "Ask me later" on "Is this the same chat?" is no longer forgotten when the phone is turned (#198).
- BUG-24: messages with the same text in the same minute and from the same sender each get their own fingerprint, so an export taken inside a repeated minute no longer drops the later one. Anything already filed is not sent again (#199).
- Help: two answers now say that "Ask me later" survives turning the phone and that a missing chat folder is created again.
- Help: the answer on where chats show up no longer says a chat's emails always group into one thread; Gmail, for example, lists each day separately.
- SEC-18: a test now runs the real backup export over a large database and checks it writes in small pieces. Nothing changes for users (#202).
- KT-13: a smoke test opens every screen, rotation tests cover the screens that keep state, the pure helpers moved out of MainActivity.kt unchanged, its screen state is grouped into plain holders, and each tab's routes are in their own file. Nothing changes for users (#200, #201, #208, #210).

## 3.0.6

Released 2026-11-19 (versionCode 52). Safer uploads: no repeated sending, Stop works, and a live MB line.

- BUG-26: one email is no longer uploaded again and again after a failure. At most two uploads per email per run, and Stop now cuts an upload in progress and ends the run as stopped, not failed (#171).
- D185: an upload whose result was never learned is remembered per message and checked on the server in the next run before anything is sent again (#174).
- BUG-24: two messages with the same text in the same minute are never split across emails (#168).
- UX-11: while an email uploads, a second line shows "Sending email 3 of 3: 7 / 17 MB" in the app and the notification, and the progress bar moves within the email (#184).
- BUG-25: the app no longer repeats its database migrations on every progress check, which also stops the log spam (#182).
- SEC-09: audit fixes. An upload that was cut off is looked up before it is sent again. A backup that would switch Delete after import on asks you first. Restored settings are checked. Spreadsheet formulas in the Chats CSV export are neutralised. A backup file picked for restore is size-capped. The app is excluded from cloud backup, and the privacy text says so (#169).
- SEC-10: when the mail provider says it is limiting connections, the app waits 30, 60 and 120 seconds and then stops with a clear message; Stop ends the wait at once (#173).
- SEC-11: build dependencies are checksum-verified, dev packages are pinned, and Dependabot is on (#172).
- SEC-12: a test proves a certificate for the wrong host name is refused (#170).
- SEC-13: the backup export no longer loads the whole database into memory. A server that greets as already signed in is refused for the built-in providers. A message is sent to the server once per request. A custom server name is no longer put in the app-password help search link (#183).
- SEC-17: build and library updates from Dependabot: Gradle 9.9.1, Robolectric 4.18 (#187).
- SEC-19: navigation-compose 2.10.2 and lifecycle 2.11, built against Android API level 37 (#189).
- STO-10: made-up sample exports for the F-Droid reviewer (#167).

## 3.0.5

Released 2026-11-10 (versionCode 51). A same-minute message fix, clearer counts, and a corrected answer about photos.

- BUG-23: a new message sent in the same minute as the last one the app filed is no longer left out of the next sync. A message already filed is still skipped; a chat with linked (renamed) names keeps the earlier, stricter rule (#159).
- UX-08: Home and the Sync log say "not new" instead of "already there" for messages skipped because they are already in the mailbox (#160). Each chat now shows everything filed for it across all runs, on the chat page, in the Chats list and in the footer total, rather than the last run only. The import preview now says "No photos or files in this export." when there is no media, or how many photos or files were left out when the export says so (#162).
- DOC-03: Help and the user guide now say that a later export with media only brings attachments for newer messages. To get older photos and files, use Reset on that chat after deleting its mail, then export with media and sync, and the answer on exporting now advises Include media the first time (#158, #161).

## 3.0.4

Released 2026-11-04 (versionCode 50). A notice for skipped oversize exports, and a sample chat on the public site.

- UX-07: when the watched folder skips an export over the 600 MB limit, the app posts one quiet notification with a count only (no file or chat names). It does not repeat for the same set of files, respects the notifications setting, and Help and the user guide mention it (#154).
- STO-09: a made-up sample chat export is published on the public site for store reviewers, with a test that guards its contents; no change to the app (#156).

## 3.0.3

Released 2026-11-02 (versionCode 49). Unreadable exports, background sharing, small fixes.

- REA-01: the README has a Get it on Obtainium badge (#147).
- UX-06: the failed-runs line on Home counts only failures since the Sync log was last opened (#148).
- BUG-20: the progress percent stays on one line (#149).
- BUG-19: an export whose chat text cannot be read moves out of the queue to a "Cannot be read" list on Home and the Sync queue, with Remove, instead of being retried on every sync (#150).
- BUG-22: removing an export from the queue no longer lets the watched-folder setting move or delete the original file in the watched folder (#150).
- BUG-21: a photo or video that is too big is left out of the email without being loaded into memory (#151).
- Sharing an export to the app now copies it in the background, accepts content links only, and caps the size at 600 MB; a watched-folder file over the cap is skipped, and the status line after Sync now says so (#152).

## 3.0.2

Released 2026-10-29 (versionCode 48). Help and docs update.

- DOC-02: Help and docs brought up to date with 2.9.0 to 3.0.1 (#144).
- Store listing text names WhatsApp again (#143).
- CUT-04: the build fails if the bundled NOTICE has CRLF line endings (#145).

## 3.0.1

Released 2026-10-26 (versionCode 47). Build fix so the app builds on newer Java
versions; no change in how the app works.

## 3.0.0

Released 2026-10-25 (versionCode 46). The redesigned Settings.

- UX-01: Settings and Advanced are now lists of rows with icons and one-line
  summaries. Dropdowns became dialogs with Cancel, help and the privacy policy
  moved to a Help screen, and Run setup again has a back button.

## 2.9.2

Released 2026-10-22 (versionCode 45). Renamed contacts are recognised.

- A chat that was renamed in WhatsApp is now recognised as the same chat and
  linked to its earlier history, instead of starting over as a new chat.
- Chats whose names are written in non-Latin scripts (Devanagari, Arabic,
  Chinese and so on) now each get their own identity, so two different
  chats no longer risk being treated as one.
- Answering "Is this the same chat?" now says so when saving the answer
  failed ("Couldn't save your answer. Please try again."), and the question
  stays open so you can answer again.
- A background sync that is waiting for that answer now shows one
  notification, with no chat name in it. It clears when you open the app.
- Space left over from older versions is freed on the first start.
- The "Is this the same chat?" question no longer disappears when you tap outside it; a held chat shows as waiting on Home with a button to answer it, and a sync you start yourself says when it held a chat.

## 2.9.1

Released 2026-10-22 (versionCode 44). A much smaller download.

- The app no longer carries the Python runtime the old sync engine needed,
  so it is about 3 MB instead of 23 MB. Settings, history and syncs carry
  on exactly as before.
- The Open-source licences screen and the root `NOTICE` file now list only
  what the app still uses: AndroidX and Jetpack Compose, the Kotlin
  standard library and kotlinx.coroutines (all Apache-2.0). The Python
  runtime, python-dateutil and six entries are gone.
- JUnit 4 (EPL-1.0) is kept as a test-only dependency and does not ship in
  the app.

## 2.9.0

Released 2026-10-21 (versionCode 43). A new sync engine, written entirely
in Kotlin. Needs Android 11 or newer; phones on Android 7 to 10 stay on
2.2.0. Upgrading keeps your history, so nothing is mailed twice.

- Photos and files sent with a caption are now attached.
- Cancel stops promptly, between two emails of the same chat export, and a
  stopped run is shown as stopped rather than failed. A Stop that arrives
  during recovery of an interrupted run reads as stopped, not "Still
  running", and a force close after Stop no longer re-runs the sync.
- Each chat export is removed from your phone once its sync completes.
- An export that reads as zero messages is kept and reported instead of
  being silently dropped.
- The end-of-sync notification is no longer lost when the sync ends.
- Each part of a long chat now carries its "Part k/N" label on its subject.
- The picture of what was last synced no longer steps backwards after a
  recovered run, and recent runs, senders and chats list in a stable order.
- Restoring a backup is stricter: the restored database is size-capped,
  `messages_cutoff` is carried across, and history of the wrong type is
  refused rather than half-loaded.
- Added third-party licence notices: a root `NOTICE` file covering every
  component that shipped inside the APK, plus an "Open-source licences"
  screen (Settings -> Help & About) that bundles the same text into the app.
  A guard test fails the build if a runtime dependency is added without a
  matching NOTICE entry.
- The privacy policy is rewritten for this version.
- The Kotlin tests now also run on real Android (emulator jobs on API 30
  and 34).

## 2.2.0

Six batches of work since the 2.1.5 / `windows-final` tag:

- **Batch 1** -- chat-sender tracking and a self-sender state field, the
  groundwork for working out which name in an export is the app user's own.
- **Batch 2** -- a Me row on the masthead, Me name entry moved into its own
  screen, a Me strip on the chat detail screen, and a one-time Home banner
  the first time the app learns the user's name from an export.
- **Batch 3** -- easier app-password entry during setup, and promoting the
  common mail providers (with AOL added) ahead of the rest of the list.
- **Batch 4** -- a four-step first-run setup that replaces the earlier,
  longer walkthrough.
- **Batch 5** -- Basic and Advanced settings sections, with follow-up polish
  (back-button labels, chip wrapping) and a bounded "Test connection" that
  always returns instead of being able to hang.
- **Batch 6** -- "Save & connect" made to share that same bounded,
  exactly-once connection check as "Test connection"; the dead
  `fadingEdgesHorizontal` helper removed; the FAQ kept in sync between
  `HelpScreen.kt` and `docs/user-guide.md`, and the user guide's leftover
  Windows-desktop wording corrected to describe the Android app; version
  bump to 2.2.0 (versionCode 42).
- **Batch 7** -- Backup & restore moved out of the Settings row list into its
  own screen, reached the same way as Mail account, Me and Advanced; its
  Settings row now carries a status pill ("Backed up `<date>`", "Backup due"
  or "No backup") so the state is visible without opening the screen.
- **Batch 7 follow-up** -- fixed a bug (confirmed on the Nord) where the Mail
  account screen and Settings kept showing the pre-restore mailbox (e.g.
  Gmail with a blank email) right after a successful restore, even though
  the restored settings were already correctly saved -- reopening the app
  was the only workaround, and pressing "Save & connect" without it would
  have overwritten the restored account with defaults. Also added a "Moving
  from another phone? Restore from a backup" option on the very first screen
  of a fresh install, so setting up a new phone from a backup no longer
  means clicking through to Settings first; a successful restore there can
  continue straight into mail setup with the restored provider and email
  already filled in.
- **Batch 7b** -- a restore during first-run setup no longer walks the user
  through "Step 3 of 4" and "Step 4 of 4"; it finishes at the app-password
  step and lands on Home, the same as skipping mail setup for later. Every
  successful restore, on first run and on the Backup & restore screen, now
  shows an inline summary of what came back (chats, already-sent count,
  cutoffs, mail account and the settings the bundle carried) and what still
  needs redoing (app password, watched folder) -- never a dialog or toast.

The Windows desktop app is not part of this or any future release; it ended
at v2.1.5 (tag `windows-final`), per `docs/RELEASING.md`.

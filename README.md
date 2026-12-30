# Chat Mail Sync

Sync exported WhatsApp `.txt` (or `.zip`) chats into your own mailbox. Each chat
becomes an email thread under a `WhatsApp/<Chat Name>` label/folder, with messages
rendered as a readable, WhatsApp-style HTML conversation (inline images, attached
media). Mail is delivered over IMAP with an app password, which works with any
provider: Gmail, Yahoo, iCloud, Fastmail and more.

Currently supports WhatsApp chat exports. The name does not box the app in:
other chat sources can be added without another rename.

Chat Mail Sync is an **Android app**, written in Kotlin with a
Compose interface. It needs Android 11 or newer on a 64-bit ARM phone
(`arm64-v8a`). The sync engine is Kotlin and the app contains no Python.

> **Looking for the non-technical user guide?** See [docs/user-guide.md](docs/user-guide.md).

---

## Where to get it

| Route | Notes |
|---|---|
| [GitHub releases](https://github.com/harshalambani/ChatMailSync/releases) | The signed APK. Use [Obtainium](#installing-from-github-with-obtainium) to be told about updates. |
| [Xiaomi GetApps](https://global.app.mi.com/details?id=com.chatmailsync.app) | Install and update like any store app, on a Xiaomi, Redmi or POCO phone or any phone with GetApps. |
| PhonePe Appstore | Available there; search for Chat Mail Sync. |
| Google Play | Closed test for now, not yet open to everyone. |
| F-Droid | Inclusion is in review. It is **not** on F-Droid yet. |

Every build from the GitHub release, GetApps, PhonePe Appstore and Google Play
is signed with the project's own release key, and that key never changes, so
updates install cleanly over each other. An APK signed with a different key,
such as the F-Droid build once it exists, cannot be installed over one of these.
Moving between them means uninstalling first, so save a backup first: see
[docs/switching-to-fdroid.md](docs/switching-to-fdroid.md).

### Installing from GitHub with Obtainium

A bare APK never tells you when it is out of date. **Obtainium** is a free,
open-source app installer that tracks a project's releases and offers you the
update as soon as one is published.

If Obtainium is already on your phone, tap this badge. It opens **Add App** with
everything filled in, so you can skip to step 3.

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.chatmailsync.app%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fharshalambani%2FChatMailSync%22%2C%22author%22%3A%22harshalambani%22%2C%22name%22%3A%22Chat%20Mail%20Sync%22%7D"><img src="docs/images/badge_obtainium.png" alt="Get it on Obtainium" height="48"></a>

1. Install [Obtainium](https://github.com/ImranR98/Obtainium) (itself available from
   F-Droid or its own releases page).
2. In Obtainium, tap **Add App** and paste
   `https://github.com/harshalambani/ChatMailSync`.
3. Install. Obtainium will notify you of every future release.

### Connect a mailbox

There is nothing to obtain from a provider console. Create an app-specific
password at your mail provider (Gmail: <https://myaccount.google.com/apppasswords>),
then open **Settings > Mail account** in the app, pick your provider (which
fills in host and port), enter the address and the app password, and tap
**Connect**.

---

## How it works

Messages flow from a drop folder, through a parser and deduplication layer, into
your mailbox over IMAP:

```
inbox  ->  parser  ->  dedup (SQLite)  ->  mail push (IMAP APPEND)
```

- Messages are added with `APPEND`, never sent. Nothing leaves your mailbox
  and no sending quota is consumed.
- Per-chat sync state lives in a SQLite database on the phone; re-running a sync
  only pushes new messages. **That state is per-instance, not per-mailbox**: it
  sits next to the instance that wrote it, and nothing about it reaches the
  mailbox. Use one instance per mailbox. Any second instance pointed at the same
  account knows nothing about what the first sent and re-archives the same
  chats. That is *any* second instance: another phone, or a reinstall that did
  not restore its data. The app can add mail but never remove it, so the cleanup
  is manual. Replacing an instance is fine: carry the backup across.
- When a sync of a chat completes, the app deletes its own copy of the export,
  unless that chat has an unanswered "Add missing messages?" question: then the
  copy stays until you answer it and a later sync completes. A failed or stopped
  sync keeps it too. A file that cannot be read is reported; one whose chat text
  cannot be read, or that holds no messages, moves to a "Cannot be read" list on
  Home until you remove it.
- Every provider caps the size of a single message (25 MB at Gmail/Yahoo,
  20 MB at iCloud; RFC 7889 `APPENDLIMIT` is honoured when advertised, and a
  refusal in flight lowers the ceiling for the rest of the run). A chunk that
  would exceed it is split; MIME encoding inflates raw bytes by roughly x1.37, so
  the projection is done on encoded size, not raw. One case cannot be split: a
  *single* media file larger than the cap on its own. That message is still
  archived, with a placeholder naming the file and its size in place of the
  media, and the file is reported in the sync summary under **media omitted**.
  The original stays in the WhatsApp export; nothing is lost, but it will never
  sync.
- An optional **watched folder** (`WatchFolderWorker.kt`) copies new exports
  into the inbox on its own. The scan is non-recursive, each source is imported
  once and ledgered by path, and the *synced-file policy* (leave, move to
  `synced/`, or delete) is applied only once delivery is confirmed, never at
  import time. It runs as a WorkManager job with a 15-minute floor.

> **Timezone note:** WhatsApp exports carry no timezone information. WhatsApp writes
> times in the phone's present time zone, and they are stored as naive local times.
> After the phone's time zone changes, times can therefore appear shifted. The app
> recognises messages already filed under the old time and asks when it is not sure.

For the full original design (date parsing, state schema, dedup logic, HTML and
media email format) see
[Completed/2026-05-27-architecture.md](Completed/2026-05-27-architecture.md). It
describes the Python reference implementation and is kept as history.

---

## Privacy and credentials

The app asks for a mail password and reads an entire chat history, so what it does
with both is stated plainly. The in-app privacy text and the hosted
[privacy policy](docs/privacy.html) are the full statement.

### How the IMAP app password is protected

The password stays on the Kotlin side, encrypted with an AndroidKeyStore AES/GCM
key that never leaves secure storage (`SecretStore.kt`), and is handed to the
sync engine only at call time. It is never pre-filled back into the password
field, never written to a log line, never put into an exception message, and
never passed through WorkManager data.

What that does and does not defend against:

- Per-app sandboxing: Android isolates the app's files from every other app on
  the device.
- The KeyStore key is not extractable, so even a copy of the app's files does not
  hand over a usable key.
- Offline disk reads (a backup, a forensic image) yield ciphertext, not the
  password.
- It does **not** defend against a compromised or rooted device. This is
  at-rest protection, not a defence against a device that is no longer
  trustworthy.

Use an app-specific password, never your account password: it reaches only the
mail service rather than your whole account, and it can be revoked at the
provider without changing anything else. It is not scoped to a subset of mail
operations, which is why the next section matters.

### What the app can do in your mailbox, and what enforces it

The app only ever adds mail: it does not download, change, delete, move or send
any message. An app-specific password is a *bearer* credential, and no provider
lets you restrict one to "append only", so the guarantee is a promise the app's
own code keeps, backed by a command surface small enough to audit by eye.

`JvmImapConnection` in `android/core/src/main/kotlin/com/chatmailsync/core/mail/`
(driven by `ImapTransport`) sends exactly ten commands over its whole lifetime:
`CAPABILITY`, `LOGIN`, `LIST`, `CREATE`, `SUBSCRIBE`, `RENAME`, `EXAMINE`,
`UID SEARCH`, `APPEND` and `LOGOUT`. `RENAME` only renames a folder the app
made. `EXAMINE` opens one of the app's own folders read-only, and `UID SEARCH`
asks it whether an email with a given Message-ID is already there, so an upload
whose result was never learned is not filed twice; only the matching number
comes back. There is no `SELECT`, `FETCH`, `STORE`, `EXPUNGE`, `COPY` or `MOVE`
anywhere in that package's IMAP code, so a message is never read, flagged or
removed. A test pins this list to the wording here, in the privacy policy, in the
help and in `AGENTS.md`. The source is public and it takes about a minute to
verify.

IMAP connections use TLS with certificate and hostname verification and carry
socket timeouts; a failed verification refuses to send credentials rather than
falling back to an unverified session. Settings and password are saved only
after the app has signed in and created (or found) its WhatsApp folder.

### Why Google sign-in was removed

A Gmail-only Google sign-in path existed until v2.0.0. It went because it was
practically unusable, not because it was less secure. The OAuth client never left
Google's **Testing** publishing status; publishing it would require Google's
verification for the restricted `gmail.insert` scope, which hinges on an annual
paid security assessment, which is not worth it for a personal tool. Testing
status limits sign-in to at most 100 listed test users and expires every consent
after 7 days. IMAP has neither limit. It was demoted in v1.6.0 and removed in
v2.0.0; putting it back is documented in
[docs/RESTORING-OAUTH.md](docs/RESTORING-OAUTH.md).

---

## For developers

The repository is an Android project plus a frozen Python reference.

```
.
├── android/        # The app. Gradle modules :app (Compose UI, WorkManager) and :core (plain Kotlin/JVM sync engine)
├── src/            # Python reference implementation. FROZEN: not shipped, kept for golden fixtures and tests
├── tests/          # Python test suite (guards and cross-language parity checks)
├── tools/          # Dev and build helper scripts (golden-fixture generation and checking)
├── docs/           # User guide, release process, privacy policy, site
├── fastlane/       # Store listing text, screenshots and per-version changelogs
├── requirements*.txt
└── AGENTS.md       # Instructions for coding agents and contributors
```

- The Python code in `src/` is the **frozen reference**: the Kotlin engine was
  ported from it and is checked against golden files it produced. Fixes go in
  Kotlin only; the Python is not changed.
- Toolchain, build and test commands, and the project's house rules are in
  [AGENTS.md](AGENTS.md). Release steps are in [docs/RELEASING.md](docs/RELEASING.md).
- A Windows desktop app existed alongside the Android app and ended at v2.1.5
  (tag `windows-final`); the repo is Android-only from here on.

Quick start (from the repository root):

```
cd android
./gradlew :app:testDebugUnitTest :core:test      # use gradlew.bat on Windows
./gradlew :app:assembleRelease                   # unsigned unless keystore.properties exists
```

---

## Licence

Chat Mail Sync is free software under the **GNU General Public License, version 3**.
See [LICENSE](LICENSE) for the full text.

In short: you may use, study, modify and redistribute it. If you distribute a
modified version, that version must also be GPL-3.0 and its source must be
available.

That is a deliberate choice for an app of this kind rather than a default. Chat Mail
Sync asks for a mail password and reads an entire chat history, and the only real
reason to trust it is that you can read exactly what it does with both. A permissive
licence would allow someone to ship a closed, unverifiable fork under a similar name
and inherit that trust without earning it. Copyleft means every descendant of this
code stays as readable as this one.

The APK also embeds several third-party components under their own (non-GPL)
licences: AndroidX/Jetpack Compose, the Kotlin stdlib and kotlinx.coroutines. The
app bundles no Python runtime and no Python packages. See [NOTICE](NOTICE) for the
full list and licence texts; the same content is bundled into the app itself,
reachable from Settings > Help > Open-source licences.

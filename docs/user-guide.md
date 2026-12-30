# Chat Mail Sync — User Guide

A friendly, step-by-step guide to backing up your WhatsApp chats into your
mailbox. No technical knowledge needed.

---

## 1. What this app does

WhatsApp lets you **export** a chat to a file. On its own, that file is hard to
read and easy to lose.

This app takes those exported chat files and copies the conversations into
**your mailbox**, where they're:

- Searchable, like any other email.
- Organised under labels/folders — one per chat, all grouped under **WhatsApp**.
- Shown as a tidy, WhatsApp-style conversation, with photos and files included
  (if you exported them).

It **adds** the messages to your mailbox. It never sends anything, never deletes
anything, and never posts anything back to WhatsApp.

It needs Android 11 or newer, on a 64-bit ARM phone.

---

## 2. One-time setup: connecting to your mailbox

Before the first sync, the app needs permission to add messages to your mailbox.
It does that with an **email app password (IMAP)**, which works with Gmail,
Yahoo, iCloud, AOL, Fastmail and any other IMAP mailbox.

### Email app password (IMAP)

An "app password" is a separate password your email provider generates for one
app. It only works for mail, and you can revoke it at any time without changing
your real password.

1. Create an app password with your provider. For Gmail, go to your Google
   Account → Security → 2-Step Verification → App passwords; Google shows the
   password as four groups of four letters with spaces between them (like
   "abcd efgh ijkl mnop") and you can paste it exactly like that, spaces and
   all. For Yahoo, you can create one inside the Yahoo Mail app, in your
   account security settings, or from a browser on Yahoo's account security
   page. (Most providers require two-factor authentication to be on before
   they will issue one.)
2. Open the app and tap the **Settings** tab (bottom of the screen).
3. Tap **Mail account**. That opens the Mail account screen, with a labelled
   back arrow to return to Settings.
4. Choose your provider (Gmail, Yahoo, iCloud, AOL, Fastmail, or a custom
   IMAP server — host and port fill in automatically for the known ones).
5. Enter your email address and the app password, then tap **Save & connect**.
6. The connection pill (shown at the top of every screen) turns **green** and
   says **Connected**.

This does not expire. To disconnect later, open **Mail account** and tap
**Forget saved password**.

---

## 3. Exporting a WhatsApp chat to a file

Chat Mail Sync is an Android app. If you're exporting from WhatsApp on the same
Android phone, you can share the export straight into Chat Mail Sync (see
section 4) — nothing needs to leave the device.

> **One chat at a time.** WhatsApp has no multi-select export — you cannot tick
> several chats and export them together. Each chat has to be exported on its
> own, from inside that chat. The app itself has no such limit: once the files
> are on the phone you can add as many as you like at once and sync them in one
> run.

Exports are read with their photos and files when WhatsApp is set to Arabic
(Egypt), Bengali, Chinese (simplified), Dutch, English, French, German,
Gujarati, Hindi, Indonesian, Italian, Japanese, Marathi, Polish, Portuguese
(Brazil), Portuguese (Portugal), Russian, Spanish, Tamil, Telugu or Turkish.
With a language other than English, also set the phone to the 24-hour clock. In
other languages the app may read the text but cannot link photos and files, and
some it cannot read at all. English is the safe choice.

### On Android

1. Open the chat you want to back up.
2. Tap the **⋮** menu (three dots) in the top-right.
3. Tap **More** → **Export chat**.
4. Choose **Include media** (to keep photos and files) or **Without media**.
   Choose **Include media** if you want the chat's photos and files, and also if
   you want the text written under them: with **Without media** WhatsApp leaves
   those captions out of the export as well. With **Include media**, a photo that
   is no longer on the phone comes only as WhatsApp's note `<Media omitted>` with
   its caption.
5. Choose where to save or how to share the file.

With either choice, today's WhatsApp gives a **`.zip`** file. An older WhatsApp may
give a **`.txt`** file instead, and the app takes both.

### On iPhone (iOS)

Exports made on an iPhone are not supported. The app cannot read them: such a file
reads as zero messages, it is set aside under **Cannot be read** on Home, and
nothing is sent from it.

---

## 4. Adding chat files to the app

Once the export file is on your phone:

- **Share it straight from WhatsApp** — after exporting, pick this app from the
  share sheet. It lands in the queue with nothing else to do, **or**
- On the **Home** tab, tap **Choose exports to import** (or **Add more
  exports…** once something is already queued) and pick the file(s) with
  Android's own file picker — you can select several `.txt`/`.zip` files at
  once, **or**
- Nominate a **watched folder** and let the app collect files from it for you
  (see section 6 below).

Added files appear in the queue on **Home**, with a count like
"2 files ready to sync". You can add several chats at once.

### Letting the app fetch them for you — the watched folder

If your exports always land in the same place (a folder inside Downloads, for
example, or a folder your phone syncs to), the app can collect them itself, on a schedule if you want
one. That is section 6.

---

## 5. Running a sync

1. On the **Home** tab, make sure the connection pill (top of the screen) says
   **Connected**.
2. With one or more exports queued on Home (it reads "N files ready to sync"), tap **Sync now**.
   - Want a practice run first? Tap **Try it first, without sending anything**
     (shown the first time, before you've ever synced) to turn on **Test run**.
     While it's on, the button reads **Run test sync** and reports what *would*
     happen without changing your mailbox — turn it off again from the banner
     above the button, or in **Settings -> Troubleshooting**.
   - **Chunk size** — how much of the conversation goes into each email
     (**hourly**, **daily** (default), or **weekly**) — is set ahead of time in
     **Settings -> Advanced**, not chosen at sync time.
3. A progress screen opens and shows how far along the sync is. Backing out of
   it (or the app being closed) doesn't stop the sync — it keeps running, and
   the collapsed sync bar at the bottom of every screen shows it's still going
   and reopens the full view on tap.

When it's done, the result appears on Home under **Last result**, and each
synced chat is browsable under the **Chats** tab. Once a sync completes, the app
deletes its own queued copy of each export, unless that chat has an unanswered
"Add missing messages?" question: then the copy stays until you answer it and a
later sync completes. Your original is left alone unless **After import** says
otherwise. When the result ends its counts with "All 600 messages are accounted
for.", every message in the exports is in your mailbox, was held back by your
cutoff date, or was left out at your answer; without that line, look at the
messages above it.

If a **cutoff date** is set (in Settings -> Advanced), a card above the inbox says so, and
nothing older than that day is sent. The card stays there for as long as the
cutoff does; it is not a notice to dismiss. The FAQ in section 8 covers what
the cutoff does and does not do.

---

## 6. Scheduling: having it sync on its own

There is one scheduling mechanism, and it is the **watched folder**: you nominate
a folder, the app checks it on an interval, and anything new it finds is imported
and synced without you opening anything. There is no separate "sync every N
hours" setting, because with nothing new in the inbox there would be nothing for
it to do.

### Setting it up

1. **Settings -> Advanced -> Watched folder -> Choose folder** and pick the folder (Android's
   own file picker, so it can be a cloud folder your provider exposes there). Android
   refuses the Downloads folder itself and the top of the storage; a folder inside
   Downloads works.
2. **Check and sync** in the same section looks immediately, and sends whatever
   it finds, whether or not auto-import is on.
3. Turn on **Auto-import** and choose an interval.
4. **After import:** *Leave in place* (default) · *Move to a
   "synced" subfolder* · *Delete after import*.

**Interval options:** every 15 min (default) · every 30 min · every
hour · every 3 hours · every 6 hours · every 12 hours · once a day.

**There is no option shorter than 15 minutes.** Android's background scheduler
enforces that as a hard floor. No app of any kind can go under it.

Android checks on its own schedule even with the app closed — that is the whole
point of doing it through the system scheduler.

### The interval is a floor, not a promise

Android treats a periodic job as "not more often than this", never "exactly
this". A tick can be delayed — by minutes on a phone in use, by hours on one that
is idle in Doze — and several may be batched together to save power. Set it to
every hour and you should expect roughly hourly, not on the hour.

The scan itself needs no network. The sync it triggers does, so if the phone is
offline when a tick fires, the files are imported and wait in the inbox for the
next run rather than failing.

### Making the schedule reliable — battery optimisation (Android)

The single most common reason a schedule "stops working" is Android's battery
optimisation putting the app to sleep. If auto-import matters to you, exempt the
app once:

- **Stock Android:** Settings -> Apps -> **Chat Mail Sync** -> **Battery** ->
  **Unrestricted**.
- **Samsung (One UI)**, which is stricter and will otherwise stop the schedule
  within a day or two of non-use: Settings -> **Battery** -> **Background usage
  limits** → make sure Chat Mail Sync is **not** in *Sleeping apps* or *Deep
  sleeping apps*, and add it to **Never sleeping apps**. Also turn off *Put
  unused apps to sleep* if you use the app infrequently.
- **Xiaomi / Oppo / Vivo / OnePlus:** in addition to the above, these keep a
  separate "Autostart" or "Startup manager" permission. Enable it for the app, or
  background work stops after a reboot.

None of this affects manual syncs or **Check and sync** — those run in the foreground
while you are looking at the app, so the system leaves them alone. It only
affects unattended checks.

> **Battery cost.** The check is cheap — a directory listing — but it is not
> free, and a sync that follows it uses the network. Once a day suits most
> people; every 15 minutes is for a folder that genuinely receives exports
> through the day.

### What is *not* scheduled

- **Nothing is scheduled unless you nominate a watched folder.** Files you
  share in or import by hand sit in the inbox until you sync.
- **There is no continuous, live sync.** Each run is a single pass over whatever
  is waiting.

### Rules the watched folder follows

- Only the nominated folder is looked at. Subfolders are ignored — which is also
  why the `synced` subfolder is never re-imported.
- `.txt` and `.zip` only, the same as a manual import.
- Each source file is picked up exactly once, however often the check runs.
- The **After import** setting is applied only once a file has
  genuinely reached your mailbox. A sync that fails, or that you stop, leaves
  your originals exactly where they are.
- If a file cannot be moved or removed, the app says so and leaves it alone
  rather than losing it.
- If no mail account is connected when a check finds something, the files are
  imported and left in the inbox with a note, not thrown away.

---

## 7. Where your messages appear

Open your mail app or webmail and look for a **WhatsApp** folder. Inside it there
is one folder per chat, named after the chat, e.g. **WhatsApp/John Doe**,
**WhatsApp/Family Group**. If a chat's folder is missing, for example because you deleted it, the next sync creates it again.

**On Gmail**, folders show as labels: a **WhatsApp** label in the left-hand list
(in the Gmail app, in the menu), with one label per chat under it.

![Gmail labels list: a WhatsApp label with one label per chat under it](images/user-guide/mailbox-labels.png)

*The labels list in Gmail on the web, with the account address hidden.*

Each email holds one day of the chat (or the chunk size you chose), filed under the
chat's folder. Whether your mail app shows them as one thread depends on the app:
Gmail, for example, lists each day separately.
Opening one shows the messages laid out like WhatsApp, with photos shown inline
and other files attached for download.

![One archived chat email, laid out like WhatsApp with an attached index file](images/user-guide/mailbox-chat-email.png)

*One archived chat email in Gmail on the web, with the account address hidden.*

![The emails inside one chat label, one per day of the conversation](images/user-guide/mailbox-chat-thread.png)

*The emails under one chat's label in Gmail on the web, with the account address hidden.*

---

## 8. Troubleshooting & FAQ

Every entry below is one question and one answer: **Q.** is the question, **A.**
is the answer, and a rule separates one from the next. The Android **Help &
FAQ** screen carries the same questions in the same order.

---

### Q. How do I export a chat from WhatsApp?

**A.** On your phone, open the chat → the three-dot menu → **More** → **Export
chat**, then choose **Include media** or **Without media** (today's WhatsApp
gives a `.zip` with either). Choose **Include media** if you want the chat's photos
and files, and the text written under them. Exports are read with their photos
and files when WhatsApp is set to Arabic (Egypt), Bengali, Chinese (simplified),
Dutch, English, French, German, Gujarati, Hindi, Indonesian, Italian, Japanese,
Marathi, Polish, Portuguese (Brazil), Portuguese (Portugal), Russian, Spanish,
Tamil, Telugu or Turkish. With a language other than English, also set the phone
to the 24-hour clock. In other languages the app may read the text but cannot
link photos and files, and some it cannot read at all. English is the safe
choice.
Exports made on an iPhone are not supported. Section 3 has the longer version. One chat at a time — WhatsApp has no multi-select export — but the app
itself will take as many exported files at once as you have.

---

### Q. Why doesn't the app "send" my messages anywhere?

**A.** Because nothing is being sent. The app uses the mail command that *adds*
a message to a mailbox (IMAP APPEND), which is the same thing your mail client
does when it saves a draft or files a copy of an outgoing message. Your chats
land in your own mailbox and nobody else receives anything.

---

### Q. Where do my chats show up in my mailbox?

**A.** In a folder called WhatsApp, with one folder inside it for each chat, named
after the chat. On Gmail these show as labels: a WhatsApp label with one label per
chat under it. Each email holds one day of the conversation (Settings -> Advanced ->
Chunk size can make it an hour or a week instead). Whether your mail app shows a
chat's emails as one thread depends on the app: Gmail, for example, lists each day
separately. If you exported with media,
photos show inside the email and other files come as attachments. You can search
them like any other mail. If a new folder doesn't show yet, refresh your mail
app's folder list. If a chat's folder is missing, for example because you deleted it, the next sync creates it again.

---

### Q. What can the app reach in my email account?

**A.** Nothing outside the mailbox. What you hand it is an *app password*, and
that is a mail credential rather than an account one — it works with the mail
protocols and nothing else. It cannot sign in to your provider's website or app,
cannot reach your files, photos, contacts or calendar, cannot see or change your
account settings, and cannot change your real password. You create it separately
from your normal password, and you can revoke it on its own, from your provider,
whenever you like — that ends this app's access without disturbing anything
else you use. What it can do *inside* the mailbox is the next question.

---

### Q. What stops it reading or deleting my mail?

**A.** Inside the mailbox, the app's own code — and it is worth being plain
about that. No provider can issue a password limited to one mail operation: any
credential that can add mail can technically read and remove it too. What the app
does with it is use ten commands and no others: CAPABILITY, LOGIN, LIST, CREATE,
SUBSCRIBE, RENAME, EXAMINE, UID SEARCH, APPEND and LOGOUT. In plain words it signs
in, reads the names of the mailbox's folders, creates, renames and subscribes to its own
folders, adds a message, and,
to avoid filing an email twice, opens its own folder read-only and asks whether an
email with a given Message-ID is there (the answer is only a number). It never
downloads, changes or removes a message. The source is public if you or anyone
else wants to verify it: [github.com/harshalambani/ChatMailSync](https://github.com/harshalambani/ChatMailSync).

---

### Q. Where is my email app password kept?

**A.** Encrypted at rest, on the phone you entered it on, with a key held in the
phone's Android Keystore, which never leaves the phone's secure hardware. It is
never written into the app's settings file, never shown back to you in the
password box after saving, and never included in a log line or an error
message. It is only ever sent to the mail server you entered it for: if you
change the provider, server or address, the app asks for it again.

---

### Q. The app says "Not connected", or authorising fails.

**A.** Double-check the email address and app password under **Settings -> Mail
account**, and that the app password hasn't been revoked by your provider. The
app password is the usual culprit — providers revoke it if you turn off
two-factor authentication, and some expire it on their own.

---

### Q. Why doesn't it just sign in with Google or Microsoft?

**A.** Because that route is only open to apps the provider has formally
reviewed, and the review is not free. Google caps an unreviewed app at 100 users
and expires its sign-in roughly every 7 days; getting past that means going
through Google's verification, which for anything touching Gmail requires a
security assessment by an approved third party — paid for, and repeated every
year. Microsoft, Yahoo and Apple each have their own registration and review to
satisfy separately: it is one process per provider, not one piece of work. Chat
Mail Sync is free and takes no money from anyone, so there is nothing to fund
that with.

An app password works on every provider in the list, does not expire, and can be
revoked on its own. The honest trade-off is that you type a secret into the app
instead of clicking a consent screen, which is why two of the questions above set
out exactly what that secret can and cannot touch.

One consequence worth knowing: Microsoft no longer allows app passwords on any
of its mailboxes — work and school (Microsoft 365) accounts lost basic
authentication first, and personal Outlook.com, Hotmail, Live and MSN accounts
followed in September 2024 — so a Microsoft mailbox cannot be used as the
destination at all.

---

### Q. Which mail services can I use with this app?

**A.** Gmail and Yahoo are tested end to end. iCloud and AOL should work the
same way but haven't been tested yet. Any other mail service that offers app
passwords over IMAP should also work: pick **Custom** and enter its IMAP
server and port. That includes paid services such as Fastmail or Mailbox.org.
Outlook.com and Hotmail (or any other personal Microsoft mailbox) can't be
used: Microsoft no longer allows app passwords for those accounts, and this
app has no other way to sign in.

---

### Q. I set the app up on a new phone, and it wants the password again.

**A.** That is expected, not a fault. The saved app password is encrypted with a
key tied to the Android Keystore on the particular phone it was entered on. Moved
to a new phone, or reinstalled after an uninstall, the app cannot unlock it.
Nobody who picks up the phone can read your password either, which is the
point. Your app password is still valid at your provider: just enter it again
under **Settings -> Mail account** on the new device.

---

### Q. My file doesn't show up in the inbox.

**A.** Only `.txt` and `.zip` files are accepted. Make sure you exported the chat
(not a screenshot or contact card), and that the file actually arrived — shared
to the app or picked with **Choose exports to import** on Home. If it came from
another app or a watched folder, close the app completely and open it again; that
re-reads the queue.

---

### Q. My photos and files didn't come through.

**A.** There are two usual reasons.

1. The chat was exported **Without media**. Export it again with **Include media**
   and sync. The app finds the photos and files it never filed, with their
   captions, and asks "Add missing messages?"; tap "Add them". Only a photo that is
   still on your phone can come.
2. WhatsApp was set to a language the app does not fully read (the list is under
   "How do I export a chat from WhatsApp?"). The preview and the sync result say
   how many photos or files are not linked to a message. Set WhatsApp to English, export
   again with **Include media** and sync. In "Add missing messages?" tick the box
   "Also add N that may already be filed" and tap "Add
   them". Their text may then be in the mailbox twice.

A message that is already filed is never sent again. If its photo was missing in
that export, only **Reset (forget sync history)** on that chat brings it: it tells
you to delete that chat's mail from your mailbox first. If you skip the delete, you
get a second copy of every message.

Photos from an export in another language that an earlier version filed without
them are offered in "Add missing messages?": see "A chat asks "Add missing
messages?". What is that?".

---

### Q. Emoji reactions on messages didn't come through.

**A.** WhatsApp keeps them, but it does not put them in the file it exports.
**Export chat** writes one line per message — a time, a sender and the text —
and WhatsApp has chosen not to give reactions a line of their own, so they never
leave the app. Your own WhatsApp backup does carry reactions; the export is a
deliberately simpler format. That exported file is the only thing Chat Mail Sync
is ever given, so there is nothing in it to import — and no setting on either
side changes that.

An emoji somebody *sent* as a message of its own comes through normally; it is
only the tap-and-hold reaction on someone else's message that the export leaves
behind. The same goes for anything else **Export chat** omits: the app can never
show more than WhatsApp put in the file.

---

### Q. All my own messages are on the wrong side of the conversation.

**A.** The app has not worked out which name in your exports is yours yet.

An export does not mark your own messages in any way. WhatsApp writes your
profile name in the sender position exactly as it writes everybody else's, so
there is nothing in the file that says which of the names is you. The app has
to work it out, and it does so from a one-to-one chat: that export names the
other person in its own filename, so whichever name is left over is
necessarily yours. Group chats never decide this -- there is no way to tell
from a group who the owner is -- they use whatever a one-to-one has already
established.

Until it knows, every message is drawn as if somebody else sent it. Two ways
to fix it:

- **Sync any one-to-one chat.** The app works it out on its own from that
  export and remembers it for every chat afterwards, groups included.
- **Type it in.** Go to **Settings -> Your messages** and enter your WhatsApp
  profile name, spelled as it appears in your exports. A name you type there
  always wins and the app will stop working it out; clear the box to hand the
  decision back.

That screen always states which name it is currently treating as yours and
where that name came from, so you never have to guess what the app thinks.

> **Emails already sent are not redrawn.** Setting the name changes how
> future emails are laid out, not ones already in your mailbox, and the app
> will not re-send a message it has already archived. If you want a chat laid
> out again correctly, use **Reset** on that chat after setting the name.

---

### Q. I edited a message in WhatsApp. Which version gets archived?

**A.** Both of them, as two separate emails.

A message is recognised by its text, so editing it makes it a different
message as far as the app is concerned. If the chat was already archived
before you made the edit, the original email stays exactly where it is and
the edited version arrives beside it as a new one. Nothing is overwritten,
because this app can add mail to your mailbox but never change or remove
what is already there.

Telling them apart is easy: WhatsApp marks the edited line
`<This message was edited>` in the export, and that marker is archived along
with it. The email carrying the marker is the later version.

If you only ever export a chat *after* editing it, you get the edited
version on its own -- the original was never in the file, so the app never
saw it.

---

### Q. I deleted a message in WhatsApp. Is it still in my mailbox?

**A.** That depends on whether it had already been archived when you
deleted it.

**Deleted before you exported the chat** -- it is not archived at all.
*Delete for everyone* leaves the line `This message was deleted` in the
export, and the app drops that along with WhatsApp's other notices, so it
never reaches your mailbox.

**Deleted after it was archived** -- the email is still in your mailbox, and
it stays there. Deleting a message in WhatsApp has no effect on mail that has
already been sent; the app only ever adds. If you want it gone, delete that
email yourself in your mail app.

> **Deleting the archived email does not undo the record.** The app
> remembers that it already sent that message, so it will not send it again
> on a later sync -- you are left with a permanent gap in the archive. If you
> want a chat re-sent from scratch, use **Reset** on that chat instead, which
> clears the record deliberately and tells you how to clear the mailbox
> first.

Messages *disappearing* from a later export are harmless in the other
direction: the app never treats an absence as a change, so a re-export with
deleted messages missing cannot disturb anything it has already archived.

---

### Q. What is the watched folder for?

**A.** It saves you adding files by hand. Point it at a folder — wherever your
WhatsApp exports land — and any `.txt` or `.zip` that appears there is picked up
and queued for the next sync. Android does not let any app use the Downloads
folder itself, so make a folder inside it, for example "WhatsApp chats", and
save your exports there. Only that one folder is looked at, subfolders are
left alone, and each file is picked up only once, so leaving it switched on
costs you nothing. Your original is never touched at import time: the
**After import** setting takes effect only once a file has
actually reached your mailbox, so a sync that fails, or one you stop, leaves
everything exactly where it was. Once a sync completes, the app deletes its own
queued copy of the export, unless the chat has an unanswered "Add missing
messages?" question: then the copy stays until you answer it and a later sync
completes. Section 6 covers it in full.

---

### Q. How do I make it sync on a schedule?

**A.** The watched folder *is* the schedule — there is no separate "sync every N
hours" setting, because with nothing new in the inbox there would be nothing to
do. Point it at a folder, switch on the automatic check, and pick an interval:
15 minutes to once a day, where Android's background scheduler imposes the
floor. Section 6 has every option.

---

### Q. The schedule stopped running on its own. Why?

**A.** The app keeps checking with the app closed, so the cause is almost always
battery optimisation: the system has put the app to sleep, and a sleeping app
gets no background ticks. Exempt it once — stock Android, Samsung's sleep lists
and the Autostart permission on Xiaomi/Oppo/Vivo/OnePlus are all covered in
section 6. This does not affect a manual sync, which runs in the foreground
while you watch.

---

### Q. The app says the watched folder can no longer be read. What do I do?

**A.** That happens when the watched folder is gone, or when Android no longer lets the app read it (for example the access you gave it was taken back). The check then cannot look anywhere, so it ends as a failed check and nothing is imported. The app tells you once: a quiet notification from "Chat Mail Sync" that says the watched folder can no longer be read and to pick it again in Advanced settings, under Watched folder. It is not repeated on every later check, and you only see it if notifications are allowed. If you tap "Check and sync", the status line shows the same sentence instead of a plain "Check failed". To fix it, open Settings -> Advanced -> Watched folder and pick the folder again (the same one or another). Once the app can read a folder again, checks work as before, and if it is lost again later you are told again. The schedule keeps running in the meantime. Having no folder chosen at all is not this error.

---

### Q. What do "next check around" and "Last checked" under Check interval mean?

**A.** Under Settings -> Advanced -> Check interval the app shows your interval and, once a folder is chosen, when the next automatic check is due, for example "Once a day - next check around 14:30" (also "14:30 tomorrow", or a date such as "20 Dec 14:30"; the clock follows your phone, 24-hour or am/pm). It says "around" because Android may run a background check late to save power. "next check due now" means that time has passed or a check is running. "automatic checks are off" means Auto-import is off. If no folder is chosen, or Android has no check scheduled to report, you see the interval alone, with no time. A second line, for example "Last checked 09:05" (or "09:05 yesterday"), appears after the first check and shows when the folder was last looked at. Every check counts, the automatic ones and "Check and sync", including one that found the folder lost; a run with no folder chosen does not. It tells you when the app looked, not whether anything was imported.

---

### Q. Can I stop it sending messages from before a certain date?

**A.** Yes. Set a **cutoff date** in Settings -> Advanced and nothing older than that day is
ever sent. It is a floor, not a window: there is no matching "to" date, because
the whole job of this app is to keep moving forwards. Leave it blank and
everything is sent.

An individual chat can also carry its own cutoff, set from that chat's page
under **Cutoff date**, and that one overrides the app-wide date for that chat
alone -- it is not added to it. The line under the field always names the date
actually in force, so a chat with no cutoff of its own still tells you which
floor it is standing behind.

While a cutoff is set, a card above the inbox says so permanently, rather than
as a notice you can dismiss. A floor you have forgotten about looks exactly
like an app that is losing your messages.

It cannot cause a duplicate. For a chat already archived past the cutoff, the
app carries on from where it stopped and ignores the cutoff — whichever of the
two dates is later always wins — so lowering the cutoff never re-sends
anything. What the cutoff held back is reported as its own number at the end of
a sync, kept apart from the skipped count, so "your cutoff held these back" is
never mistaken for "already sent".

---

### Q. Will I get duplicate messages if I sync the same chat again?

**A.** Not on the same device. Every message is fingerprinted, so the app
remembers what it has already saved and only adds new messages — you can safely
re-export a chat later to pick up newer messages, and the overlap is skipped
automatically. That memory belongs to this instance of the app, though, not to
your mailbox; see the next question.

---

### Q. Can two instances of the app archive into the same mailbox?

**A.** They can, but they will not know about each other, and you will get
duplicates. **Any** two instances behave this way — two phones, or two separate
installs on the same phone.

The record of what has already been archived lives in that instance's own
`sync_state.db` — nothing about it is stored in the mailbox. A second instance
signed in to the same account therefore starts from zero knowledge and re-files
every chat you give it, even chats the first one archived months ago. The app can
add mail but never remove it, so clearing the duplicates afterwards is manual work
only you can do.

> **Use one instance per mailbox.** If you want to archive from more than one place,
> give each instance its own mailbox or its own account. Replacing an instance is a
> different case — use **Settings -> Backup & restore** to carry the
> record across, and the new one picks up exactly where the old one stopped. See
> the next answer.

---

### Q. I am moving to a new phone. How do I take my history with me?

**A.** On the old one: **Settings -> Backup & restore -> Save a backup**.
It writes a small file holding the record of what has already been sent, together
with your preferences. Put it wherever you like and move it across however you
normally move a file.

On the new one: install the app, then **Restore from a backup** in the same place,
before the first sync — or tap **Moving from another phone? Restore from a backup**
right on the app's first screen, which does the same thing without waiting to
reach Settings. Your chats are not in that file and do not need to be —
they are already in your mailbox, which is the archive. What the backup saves you
is a second copy of every one of them landing there.

Your mail password is deliberately left out, so the new phone asks for it once.
Restoring **merges** rather than replaces, so a restore onto an app that has
already synced something keeps both sides, and restoring the same backup twice
does nothing the second time. A backup made by a newer version of the app is
refused ("Update this device first, then restore"), and a file that cannot be read
is refused with a sentence and changes nothing. The backup file ends in
`.cmsbackup`. You will still need to add your export files again on the new phone,
and to choose the watched folder again in **Settings -> Advanced**.

Restoring during first-run setup takes you straight to entering your app
password and then Home — it does not walk you back through the rest of the
welcome steps, since a restored phone already knows the rest. Either way, the
app shows what came back and what you still need to redo, right under the
restore button.

---

### Q. What happens if I reinstall the app or reset my device?

**A.** Your chats are safe either way — they are in your mailbox, and nothing that
happens on the device can take them out of it. What a reset, a reinstall or a
wiped device destroys is the record of what has already been sent, and without
that record the app mails every chat a second time, into a mailbox that has no
way to tell the copies apart.

The protection is **Settings -> Backup & restore -> Save a backup**. It writes that
record to a file you keep somewhere else — not inside the app's own storage, which
is the thing that goes missing. Keep a recent one; the section tells you when the
last one was taken. Android's own system backup may bring the record back too,
depending on your phone and settings, but do not rely on it. Your mail password
is in neither, so you enter it once after a restore.

---

### Q. The sync said some media was "too large to email".

**A.** Every email provider caps how big a single email can be — 25 MB at Gmail
and Yahoo, 20 MB at iCloud, more at some others. The app works within
that cap by splitting a busy day across several emails, so in almost every case
you will never notice it. One case cannot be split: a *single* file, usually a
long video, larger than the whole cap on its own. No email anywhere can carry
it.

When that happens the message is still archived — the text, the sender, the
time, its place in the conversation — and the email carries a note where the
video would have been, naming the file and its size. Only the file itself is
left out, and it will be left out on every future sync too, which is why the
sync summary lists it by name rather than letting you discover it years later.
**The video is not lost**: it is still in the WhatsApp export you imported, and
still on your phone. If you want it in your mailbox, send it to yourself
separately, or shrink it first.

One thing that surprises people: a 20 MB video does not make a 20 MB email.
Email cannot carry raw files, so everything is re-encoded on the way out, which
adds about a third — a 20 MB video arrives as a roughly 27 MB email. That is why
the practical ceiling for a single file is around 18 MB on a 25 MB provider.

---

### Q. Where do I see everything about one chat?

**A.** Tap it in the chats list. That opens a screen for that one chat, showing
when it last synced, how many messages have gone out, whether a mail thread
already exists for it and which export file it came from. The same three
actions are on it: sync just that one chat, reset it, or delete it from the
list.

**Sync just this chat** runs a normal sync limited to that chat, instead of
everything waiting in the inbox.

---

### Q. I want to re-do a chat from scratch. What does Reset do?

**A.** Open the chat and choose **Reset (forget sync history)**. This clears the
app's record of that chat. It does **not** bring its export file back: export the
chat again from WhatsApp and share it to the app, and the next sync files it
fresh. It does **not** delete anything already in your mailbox.

**Delete the old mail first.** This app can only add mail, never remove it, so if
the earlier messages are still in your mailbox the next sync files a second copy
alongside them. When a chat has already been archived, the app names the folder to
clear and asks you to confirm you have cleared it before it will reset.

> **On Gmail this needs care.** Gmail has no real folders, only labels — deleting
> the label just unlabels the messages and leaves them in All Mail, where the next
> sync still counts them as duplicates. Open the label, select every conversation,
> delete them, then empty the Bin.

**Reset all chats.** The Chats screen also has a menu (the "More" button) with "Reset all chats...", which does the same for every chat in one step: it clears what the app remembers about each chat's sent messages and thread, and keeps the chats in your list, their cutoff dates, sender choices, same-chat links and answers, and your settings. All chats or none are reset, and no mail is sent. If any mail is already archived it shows the count and tells you to delete that mail first (the same steps as above), asks "Have you already deleted that mail?" and then asks you to type RESET (capitals, nothing else) before the "Reset all chats" button works; with nothing archived, one confirmation is enough. Afterwards export each chat again from WhatsApp and share it to the app. While a sync is running both this item and each chat's own Reset button are off and say "A sync is running"; the item is hidden when there are no chats.

---

### Q. I removed a chat from the list by mistake.

**A.** Removing a chat from the list — **Delete from list** — does **not** delete
anything from your mailbox, so your emails are safe. It does forget which of the
chat's messages were already archived. If you ever import that export again, the
app has no record of what it already sent and files a second copy of every
message, unless you first delete the old mail in your mailbox. To send a chat
again on purpose, use **Reset** instead: it asks you to clear the mailbox folder
first. The button is off while a sync is running.

---

### Q. A chat is waiting for my answer. What is "Is this the same chat?"

**A.** When you share an export whose chat looks like one you already archived under another name, the app holds the file in the queue and asks "Is this the same chat?" instead of mailing everything a second time by mistake. Home marks the held file "Waiting for your answer" with an "Answer now" button, and a background check posts a notification titled "A chat is waiting for your answer". "Yes, same chat": it carries on as that chat, nothing already archived is sent again, and the mailbox folder is renamed to the new name. "No, keep separate": it is kept as a separate chat, its whole history is mailed again, and you are not asked about that pair again. "Ask me later", or the Back button, leaves it waiting. It stays hidden if you turn the phone, and comes back the next time you open the app. Tapping outside the box does nothing. If the answer cannot be saved you will see "Couldn't save your answer. Please try again." and can answer again. A held export is not synced until you answer.

---

### Q. Two different chats ended up in one mailbox folder. Why, and what can I do?

**A.** Versions up to 3.0.9 told chats apart only by the Latin letters and digits in their names. Two chats whose names differ only in an emoji, in letters of another script such as Hindi, or in a year in brackets such as (2024), were taken for one chat. Newer versions keep them apart. Only a short number at the end, such as (1) or (12), is still read as a second copy of the same file, so two chats that differ only in that are filed together: give one of them another name in WhatsApp before you export it. If an export could be a renamed chat, the app asks "Is this the same chat?". Chats that were already filed together stay together. To separate them, open that chat, use Reset, clear its old mailbox folder as the app asks, and share a fresh export of each chat.

---

### Q. A chat asks "Add missing messages?". What is that?

**A.** New messages in an export go out as usual, unless one may already be filed (see below). But an export can also hold older messages the app never filed: ones from before the archive starts, or gaps in between (for example when the first export was made without media). The app cannot delete mail, so it never adds those by itself. Photos and files from an export in another language can be among them: earlier versions filed such a message without its photo, and adding it files it a second time, now with the photo. It asks once per chat, "Add missing messages?", and shows two counts, "Before the archive starts" and "Missing in between". If some messages may already be filed, for example with different wording or at another time after a time zone change, an unticked box "Also add N that may already be filed" appears; tick it only if you accept possible duplicates. "Add them" adds the counted messages (and the boxed ones only if ticked). While both counts are 0 and the box is not ticked, "Add them" is greyed out. "No, skip" leaves them out for good and the app does not ask again. "Ask me later", or the Back button, stores nothing and keeps the export waiting; Home marks it "Waiting for your answer" with an "Answer now" button, and a background check posts a notification titled "A chat is waiting for your answer". Tapping outside the box does nothing. Messages before your cutoff date are never counted. Nothing older is sent before you answer. To change your mind after "No, skip", open the chat and tap "Ask again" beside "Skipped messages: N". The app asks again at once if that export is still in the queue, and otherwise the next time it meets those messages. That button is off while a sync is running.

### Q. What does "Cancel sync" do?

**A.** On the sync progress screen, "Cancel sync" asks the app to stop. It stops between emails, so the one being sent finishes first. Whatever has already reached your mailbox stays there and is recorded, so a later sync sends only what is still missing and nothing twice. A file that had not finished stays in the queue. The result then reads "Sync stopped", Home shows "Last sync stopped by you", and it is not counted as a failure. Backing out of the progress screen is not the same thing: the sync keeps running in the background.

---

### Q. The sync said an export could not be read and was kept.

**A.** The result begins with a line such as "1 export could not be read and was kept - see Sync log", or, for a file moved aside, "1 export could not be read and was moved out of the queue to Cannot be read on Home - Remove clears it". The notification alerts you. Nothing was sent from a file that could not be read at all. If only some messages in an export have a date or time the app cannot read, the result begins with a line such as "370 of 600 messages could not be read. The export was kept: see "Cannot be read" on Home."; the other messages were sent, and the export is kept instead of deleted (or, while "Add missing messages?" is open for that chat, it stays in the queue first). An export whose chat text could not be read, or that reads as zero messages, is moved out of the queue to a "Cannot be read" list on Home and on the Sync queue screen, and the result says so. For a zero-message export the log says "no messages found - moved to Cannot be read". Some languages write dates the app would misread; such an export is refused and kept, and nothing is sent from it. The log then says "the dates in this export do not make sense - moved to Cannot be read". Remove there clears it, and sharing a good copy with the same name queues it fresh. Any other file that could not be handled stays in the queue, and the result says "was kept - see Sync log". An export made on an iPhone, or with WhatsApp in some other languages, reads as zero messages. Check that you exported the chat itself as a .txt or .zip, open Settings -> Troubleshooting -> Sync log for the reason, then remove the file (with its X in the queue, or Remove in the list) and import a fresh export.

---

### Q. Some messages in my mailbox have day and month exchanged.

**A.** Versions up to 3.0.9 could take the month for the day when a chat was exported on a phone that writes the month first (such as English (United States)) and nothing early in the export settled it. Messages from the 13th or later of a month were then left out. Newer versions work it out from the whole export. What is already in the mailbox stays as it is and is not sent again; the messages that were left out come with the next export of that chat, some of them after the question "Add missing messages?". To have the whole chat filed with the right dates, use Reset on that chat, clear its old folder in the mailbox and export again.

---

### Q. What notifications does the app show?

**A.** While a sync runs, a progress notification keeps it going in the background. When it finishes, a "Sync results" notification says, for example, "Sync complete - 12 message(s) synced". A plain success, or a sync you stopped yourself, is quiet; a failure or a kept export alerts. If a background check holds an export for the same-chat question, "A chat is waiting for your answer" appears. If the watched folder holds an export over 600 MB, which a sync cannot read, a notification says how many were skipped, once until the set changes. If the watched folder can no longer be read, a quiet notification says so once, until the folder reads again. None of them carries a chat name. On Android 13 or newer you may be asked to allow notifications; if you decline, syncing still works but you will not see these.

---

### Q. I am switching to the F-Droid build. What do I do?

**A.** The F-Droid build is not available yet: inclusion is in review. These are the steps for when it is. F-Droid signs the app with its own key, so Android will not install it over the GitHub or store build: you must uninstall the old app first, which deletes the record of what has already been sent. Without that record the new app mails every chat a second time. So: (1) in the old app, Settings -> Backup & restore -> "Save a backup", and choose Downloads or a cloud folder, not the watched folder; the file ends in .cmsbackup and the screen shows a dated line when it is done. (2) Have your app password ready. (3) Uninstall the old app in Android settings. (4) Install the F-Droid build. (5) On the first screen tap "Moving from another phone? Restore from a backup" and pick the file. (6) Enter your app password once, then choose the watched folder again in Settings -> Advanced; both are listed under "Not restored". The backup holds the sent record, per-chat cutoff dates and your preferences, not the password, the watched folder or your export files. Android's own system backup may help on some phones, but do not rely on it. If you already uninstalled without a backup, your chats are still in the mailbox; the first sync sends them again, so delete the duplicates or set a cutoff date for each chat first. The full steps are in docs/switching-to-fdroid.md in the project repository.

---

### Q. Which Android versions does the app need?

**A.** Android 11 or newer, on a 64-bit ARM phone, which covers nearly every current phone. Phones on Android 7 to 10 stay on version 2.2.0.

---

### Q. The times on some messages look off.

**A.** WhatsApp exports don't include a time zone, and WhatsApp writes every time
in the phone's present time zone. So after the phone's time zone changes, times
in a new export can appear shifted, also for old messages. That's a limitation of
the export format, not a bug in the app. The app recognises messages it already
filed under the old time, and asks you when it is not sure.

---

### Q. Can I keep a copy of my chat list?

**A.** Yes — use the CSV export from the chat list to get a spreadsheet of all
your synced chats.

---

### Q. What can't this app do?

**A.** It cannot read your existing mail, cannot send email on your behalf, and
cannot sync continuously in the background — each sync is a one-time pass over
whatever is waiting in the inbox. It also cannot remove anything from your
mailbox, which is why several answers above ask you to clear a folder by hand. It
cannot read exports made on an iPhone, and it links photos and files to their
messages only when WhatsApp was set to one of the languages listed under "How do I
export a chat from WhatsApp?".

---

### Q. Can I run the setup walkthrough again?

**A.** Yes — Settings -> Troubleshooting -> "Run setup again" reopens it. Nothing is
cleared unless you choose to change it: an existing mailbox, watched folder or
interval is left exactly as it is unless you complete a new step that changes
it, and mail setup offers "Keep current mailbox" if one is already connected.

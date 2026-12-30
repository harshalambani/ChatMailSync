@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.chatmailsync.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Kept in sync with docs/user-guide.md by hand for now — a shared-markdown
// generator (per the screen-guides doc §9) is future work, not justified for
// this single FAQ screen yet. The questions, and their order, are the same on
// both surfaces (this screen and docs/user-guide.md); only the answers may be
// worded differently.
internal val FAQ = listOf(
    "How do I export a chat from WhatsApp?" to
        "Open the chat in WhatsApp -> tap the three-dot menu -> More -> Export chat. " +
        "Choose \"Include media\" or \"Without media\": today's WhatsApp gives a .zip with either " +
        "(an older WhatsApp may give a .txt, and the app takes both). " +
        "Choose \"Include media\" if you want the chat's photos and files, and also if you want the " +
        "text written under them: with \"Without media\" WhatsApp leaves those captions out of the " +
        "export as well. With \"Include media\", a photo that is no longer on the phone comes only as " +
        "WhatsApp's note \"<Media omitted>\" with its caption. " +
        "Exports are read with their photos and files when WhatsApp is set to Arabic (Egypt), " +
        "Bengali, Chinese (simplified), Dutch, English, French, German, Gujarati, Hindi, " +
        "Indonesian, Italian, Japanese, Marathi, Polish, Portuguese (Brazil), Portuguese " +
        "(Portugal), Russian, Spanish, Tamil, Telugu or Turkish. With a language other than " +
        "English, also " +
        "set the phone to the 24-hour clock. In other languages the app may read the text but cannot " +
        "link photos and files, and some it cannot read at all. English is the safe choice. " +
        "Exports made on an iPhone are not supported. " +
        "Then share it to this app (or use \"Choose exports to import\" on Home). " +
        "One chat at a time: WhatsApp has no multi-select export, so you cannot tick several chats " +
        "and export them together — each one has to be exported from inside that chat. This app has " +
        "no such limit; once the files are here you can import and sync as many as you like at once.",
    "Why doesn't the app \"send\" my messages anywhere?" to
        "It uses IMAP APPEND, the mail command that adds a message straight into a mailbox — the " +
        "same one your mail app uses to save a draft. Nothing is sent, no sending quota is used, " +
        "and nobody else receives these emails: they only appear in your own mailbox.",
    "Where do my chats show up in my mailbox?" to
        "In a folder called WhatsApp, with one folder inside it for each chat, named after the " +
        "chat. On Gmail these show as labels: a WhatsApp label with one label per chat under it. " +
        "Each email holds one day of the conversation (Settings -> Advanced -> Chunk size can make " +
        "it an hour or a week instead). Whether your mail app shows a chat's emails as one thread " +
        "depends on the app: Gmail, for example, lists each day separately. If you exported " +
        "with media, photos show inside the email and " +
        "other files come as attachments. You can search them like any other mail. If a new " +
        "folder doesn't show yet, refresh your mail app's folder list. If a chat's folder is " +
        "missing, for example because you deleted it, the next sync creates it again.",
    "What can the app reach in my email account?" to
        "Nothing outside the mailbox. What you hand it is an app password, and that's a mail " +
        "credential rather than an account one — it works with the mail protocols and nothing " +
        "else. It can't sign in to your provider's website or app, can't reach your files, " +
        "photos, contacts or calendar, can't see or change your account settings, and can't " +
        "change your real password. You create it separately from your normal password, and you " +
        "can revoke it on its own, from your provider, whenever you like — that ends this " +
        "app's access without disturbing anything else you use. What it can do inside the " +
        "mailbox is the next question.",
    "What stops it reading or deleting my mail?" to
        "Inside the mailbox, the app's own code — and it is worth being plain about that. No " +
        "provider can give out a limited password: any credential that can add mail can " +
        "technically read and remove it too. What the app does with it is use ten commands and " +
        "no others: CAPABILITY, LOGIN, LIST, CREATE, SUBSCRIBE, RENAME, EXAMINE, UID SEARCH, " +
        "APPEND and LOGOUT. In plain words it signs in, reads the names of the mailbox's " +
        "folders, creates, renames and subscribes " +
        "to its own folders, adds a message, and, to avoid filing an email twice, opens its own " +
        "folder read-only and asks whether an email with a given Message-ID is there (the " +
        "answer is only a number). It never downloads, changes or removes a message, and the " +
        "source is public for anyone who wants to check at github.com/harshalambani/ChatMailSync.",
    "Where is my email app password kept?" to
        "Encrypted on this device, with a key held in the Android Keystore that never leaves the " +
        "phone's secure hardware. It's never written into the app's settings, never shown in the " +
        "password box again after you save it, and never included in any log or error message. " +
        "It is only ever sent to the mail server you entered it for: if you change the provider, " +
        "server or address, the app asks for it again.",
    "The app says \"Not connected\", or authorising fails." to
        "Open Settings -> Mail account and check the host, port and email address, then enter " +
        "your app password again and save. The app password is the usual culprit — providers " +
        "revoke it if you turn off two-factor authentication, and some expire it on their own.",
    "Why doesn't it just sign in with Google or Microsoft?" to
        "Because that route is only open to apps the provider has formally reviewed, and the " +
        "review isn't free. Google caps an unreviewed app at 100 users and expires its sign-in " +
        "roughly every 7 days; getting past that means going through Google's verification, " +
        "which for anything touching Gmail needs a security assessment by an approved third " +
        "party — paid for, and repeated every year. Microsoft, Yahoo and Apple each have their " +
        "own registration and review to satisfy separately: it's one process per provider, not " +
        "one piece of work. Chat Mail Sync is free and takes no money from anyone, so there's " +
        "nothing to fund that with. An app password works on every provider in the list, doesn't " +
        "expire, and can be revoked on its own. The honest trade-off is that you type a secret " +
        "into the app instead of tapping a consent screen, which is why two of the questions " +
        "above set out exactly what that secret can and can't touch. One consequence worth " +
        "knowing: Microsoft no longer allows app passwords on any of its mailboxes — work and " +
        "school (Microsoft 365) accounts lost basic authentication first, and personal " +
        "Outlook.com, Hotmail, Live and MSN accounts followed in September 2024 — so a Microsoft " +
        "mailbox cannot be used as the destination at all.",
    "Which mail services can I use with this app?" to
        "Gmail and Yahoo are tested end to end. iCloud and AOL should work the same way but " +
        "haven't been tested yet. Any other mail service that offers app passwords over IMAP " +
        "should also work: pick Custom and enter its IMAP server and port. That includes paid " +
        "services such as Fastmail or Mailbox.org. Outlook.com and Hotmail (or any other " +
        "personal Microsoft mailbox) can't be used: Microsoft no longer allows app passwords " +
        "for those accounts, and this app has no other way to sign in.",
    "I set the app up on a new phone, and it wants the password again." to
        "That's expected, not a fault. The saved password is encrypted with a key tied to this " +
        "device's Keystore, so it doesn't travel to a new phone and doesn't survive uninstalling " +
        "the app — which is also why nobody who picks up the phone's files can read it. The " +
        "password is still valid at your provider: enter it again in Settings -> Mail account.",
    "My file doesn't show up in the inbox." to
        "Only .txt and .zip files are accepted. Make sure you exported the chat itself (not a " +
        "screenshot or a contact card), and that the share or the import actually completed — a " +
        "share sheet dismissed early leaves nothing behind. If the file came from another app or a " +
        "watched folder, close the app completely and open it again; that re-reads the queue.",
    "My photos and files didn't come through." to
        "There are two usual reasons. (1) The chat was exported \"Without media\": export it again " +
        "with \"Include media\" and sync. The app finds the photos and files it never filed, with " +
        "their captions, and asks \"Add missing messages?\"; tap \"Add them\". Only a photo that is " +
        "still on your phone can come. (2) WhatsApp was set to a language the app does not fully read " +
        "(the list is under \"How do I export a chat from WhatsApp?\"): the preview and the sync " +
        "result say how many photos or files are not " +
        "linked to a message. Set WhatsApp to English, " +
        "export again with \"Include media\" and sync. In \"Add missing messages?\" tick the box " +
        "\"Also add N that may already be filed\" and tap \"Add them\"; their " +
        "text may then be in the mailbox twice. A message that is already filed is never sent again: " +
        "if its photo was missing in that export, only \"Reset (forget sync history)\" on that chat " +
        "brings it. It tells you to delete that chat's mail from your mailbox first; without that, " +
        "you get a second copy of every message. Photos from an export in another language that " +
        "an earlier version filed without them are offered in \"Add missing messages?\": see " +
        "\"A chat asks \"Add missing messages?\". What is that?\".",
    "Emoji reactions on messages didn't come through." to
        "WhatsApp keeps them, but it doesn't put them in the file it exports. Export chat writes " +
        "one line per message — a time, a sender and the text — and WhatsApp has chosen not " +
        "to give reactions a line of their own, so they never leave the app. Your own WhatsApp " +
        "backup does carry reactions; the export is a deliberately simpler format. That exported " +
        "file is the only thing Chat Mail Sync is ever given, so there's nothing in it to import " +
        "— and no setting on either side changes that. An emoji somebody sent as a message of " +
        "its own comes through normally; it's only the tap-and-hold reaction on someone else's " +
        "message that the export leaves behind. The same goes for anything else Export chat " +
        "omits: the app can never show more than WhatsApp put in the file.",
    "All my own messages are on the wrong side of the conversation." to
        "The app hasn't worked out which name in your exports is yours yet. An export " +
        "doesn't mark your own messages in any way — WhatsApp writes your profile name " +
        "in the sender position exactly as it writes everybody else's — so the app has " +
        "to work it out, and it does so from a one-to-one chat: that export names the " +
        "other person in its own filename, so whichever name is left over is necessarily " +
        "yours. Group chats never decide this; they use whatever a one-to-one has " +
        "already established. Until it knows, every message is drawn as if somebody else " +
        "sent it. Either sync any one-to-one chat, after which the app works it out on " +
        "its own and remembers it for every chat afterwards, groups included — or type " +
        "it in at Settings -> Your messages, spelled as it appears in your exports. A name " +
        "you type there always wins and the app will stop working it out; clear the box " +
        "to hand the decision back. That screen always states which name it is currently " +
        "treating as yours and where that name came from. Emails already sent are not " +
        "redrawn: setting the name changes how future emails are laid out, not ones " +
        "already in your mailbox, and the app won't re-send a message it has already " +
        "archived. If you want a chat laid out again correctly, use Reset on that chat " +
        "after setting the name.",
    "I edited a message in WhatsApp. Which version gets archived?" to
        "Both of them, as two separate emails. A message is recognised by its text, so " +
        "editing it makes it a different message as far as the app is concerned. If the " +
        "chat was already archived before you made the edit, the original email stays " +
        "exactly where it is and the edited version arrives beside it as a new one — " +
        "nothing is overwritten, because this app can add mail to your mailbox but never " +
        "change or remove what is already there. Telling them apart is easy: WhatsApp " +
        "marks the edited line \"<This message was edited>\" in the export, and that " +
        "marker is archived along with it, so the email carrying it is the later version. " +
        "If you only ever export a chat after editing it, you get the edited version on " +
        "its own — the original was never in the file, so the app never saw it.",
    "I deleted a message in WhatsApp. Is it still in my mailbox?" to
        "That depends on whether it had already been archived when you deleted it. " +
        "Deleted before you exported the chat, and it is not archived at all: \"Delete " +
        "for everyone\" leaves the line \"This message was deleted\" in the export, and " +
        "the app drops that along with WhatsApp's other notices, so it never reaches " +
        "your mailbox. Deleted after it was archived, and the email is still in your " +
        "mailbox, where it stays — deleting a message in WhatsApp has no effect on mail " +
        "that has already been sent, because the app only ever adds. If you want it gone, " +
        "delete that email yourself in your mail app. Deleting the archived email does " +
        "not undo the record: the app remembers that it already sent that message, so it " +
        "will not send it again on a later sync, leaving a permanent gap in the archive. " +
        "If you want a chat re-sent from scratch, use Reset on that chat instead, which " +
        "clears the record deliberately and tells you how to clear the mailbox first. " +
        "Messages disappearing from a later export are harmless in the other direction: " +
        "the app never treats an absence as a change, so a re-export with deleted " +
        "messages missing cannot disturb anything it has already archived.",
    "What is the watched folder for?" to
        "It saves you importing by hand. Point it at a folder, and anything WhatsApp drops there " +
        "(.txt or .zip) is picked up and queued for the next sync. Android does not let any app use the " +
        "Downloads folder itself, so make a folder inside it, for example \"WhatsApp chats\", and save " +
        "your exports there. Switch on \"Auto-import\" " +
        "and it checks on its own on the interval you choose; leave it off and it " +
        "only looks when you tap \"Check and sync\". Only that one folder is looked at — subfolders are " +
        "left alone — and a file is only ever picked up once, so re-checking costs you nothing. " +
        "Your original is never touched at import time; the \"After import\" setting only takes " +
        "effect once the file has actually reached your mailbox, so a sync that fails or that you " +
        "stop leaves everything where it was. Once a sync completes, the app deletes its own " +
        "queued copy of the export, unless the chat has an unanswered \"Add missing messages?\" " +
        "question: then the copy stays until you answer it and a later sync completes. When the " +
        "result ends its counts with \"All 600 messages are accounted for.\", every message in " +
        "the exports is in your mailbox, was held back by your cutoff date, or was left out at " +
        "your answer; without that line, look at the messages above it.",
    "How do I make it sync on a schedule?" to
        "The watched folder is the schedule — there is no separate \"sync every N hours\" setting, " +
        "because with nothing new in the inbox there would be nothing to do. Point Settings -> " +
        "Advanced -> Watched folder at a folder, turn on \"Auto-import\", and pick an interval: " +
        "every 15 min (the default), 30 min, hour, 3 hours, 6 hours, 12 hours, or once a day. " +
        "There is no shorter option than 15 minutes: Android's background scheduler enforces that " +
        "floor and no app can go under it. Treat the interval as \"no more often than\" rather than " +
        "\"exactly\" — the system delays and batches background work to save power, so hourly means " +
        "roughly hourly. The scan needs no network; the sync it triggers does, so an offline tick " +
        "imports the files and leaves them in the inbox for the next run. \"Check and sync\" always runs " +
        "immediately regardless of the schedule. It keeps checking with the app closed — that is " +
        "what the system scheduler is for.",
    "The schedule stopped running on its own. Why?" to
        "Almost always battery optimisation: Android has put the app to sleep, and a sleeping app " +
        "gets no background ticks. Exempt it once. Stock Android: Settings -> Apps -> Chat Mail " +
        "Sync -> Battery -> Unrestricted. Samsung, which is stricter and will otherwise stop the " +
        "schedule within a day or two of non-use: Settings -> Battery -> Background usage limits — " +
        "make sure the app is not under \"Sleeping apps\" or \"Deep sleeping apps\", add it to " +
        "\"Never sleeping apps\", and turn off \"Put unused apps to sleep\" if you open the app " +
        "rarely. Xiaomi, Oppo, Vivo and OnePlus also keep a separate \"Autostart\" permission — " +
        "without it background work stops after a reboot. None of this affects manual syncs or " +
        "\"Check and sync\", which run in the foreground while you are watching; it only affects " +
        "unattended checks.",
    "The app says the watched folder can no longer be read. What do I do?" to
        "That happens when the watched folder is gone, or when Android no longer lets the app read it (for " +
        "example the access you gave it was taken back). The check then cannot look anywhere, so it ends as a " +
        "failed check and nothing is imported. The app tells you once: a quiet notification from \"Chat Mail " +
        "Sync\" that says the watched folder can no longer be read and to pick it again in Advanced settings, " +
        "under Watched folder. It is not repeated on every later check, and you only see it if notifications are " +
        "allowed. If you tap \"Check and sync\", the status line shows the same sentence instead of a plain " +
        "\"Check failed\". To fix it, open Settings -> Advanced -> Watched folder and pick the folder again " +
        "(the same one or another). Once the app can read a folder again, checks work as before, and if it is " +
        "lost again later you are told again. The schedule keeps running in the meantime. Having no folder " +
        "chosen at all is not this error.",
    "What do \"next check around\" and \"Last checked\" under Check interval mean?" to
        "Under Settings -> Advanced -> Check interval the app shows your interval and, once a folder is " +
        "chosen, when the next automatic check is due, for example \"Once a day - next check around 14:30\" " +
        "(also \"14:30 tomorrow\", or a date such as \"20 Dec 14:30\"; the clock follows your phone, 24-hour " +
        "or am/pm). It says \"around\" because Android may run a background check late to save power. \"next " +
        "check due now\" means that time has passed or a check is running. \"automatic checks are off\" means " +
        "Auto-import is off. If no folder is chosen, or Android has no check scheduled to report, you see the " +
        "interval alone, with no time. A second line, for example \"Last checked 09:05\" (or \"09:05 " +
        "yesterday\"), appears after the first check and shows when the folder was last looked at. Every " +
        "check counts, the automatic ones and \"Check and sync\", including one that found the folder lost; a " +
        "run with no folder chosen does not. It tells you when the app looked, not whether anything was " +
        "imported.",
    "Can I stop it sending messages from before a certain date?" to
        "Yes. Settings -> Advanced -> Cutoff date takes a day, and nothing older than it is ever sent. It is a " +
        "floor and not a window: there is no matching \"to\" date, because the whole job of this app " +
        "is to keep moving forwards. Leave it blank and everything is sent. A single chat can also " +
        "carry its own cutoff, set from that chat's page under \"Cutoff date\", and that one " +
        "overrides the app-wide date for that chat alone rather than adding to it; the line under " +
        "the field always names the date actually in force. While a cutoff is set, " +
        "the home screen says so in a card above the inbox — permanently, not as a notice you can " +
        "dismiss, because a floor you have forgotten about looks exactly like an app that is losing " +
        "your messages. It cannot cause a duplicate: for a chat already archived past the cutoff " +
        "the app carries on from where it stopped and ignores " +
        "the cutoff, because whichever of the two dates is later always wins. What it held back is " +
        "reported as its own number at the end of a sync, kept apart from the skipped count — see " +
        "the next answer.",
    "Will I get duplicate messages if I sync the same chat again?" to
        "Every message is fingerprinted (hashed). Re-syncing the same file, or a fresh export that " +
        "overlaps an earlier one, skips anything already pushed — nothing is duplicated in your " +
        "mailbox. That record belongs to this instance of the app, though, not to your mailbox — " +
        "see the next answer.",
    "Can two instances of the app archive into the same mailbox?" to
        "They can, but they will not know about each other and you will get duplicates. Any two " +
        "instances behave this way — two phones, or two separate installs on the same phone. The " +
        "record of what has been archived belongs to the instance that did the archiving; nothing about it is stored " +
        "in the mailbox. A second instance signed in to the same account starts from zero knowledge " +
        "and re-files every chat you give it. This app can add mail but never remove it, so clearing " +
        "the duplicates afterwards is manual work. Use one instance per mailbox, or give each its own " +
        "account. Replacing an instance is a different case: carry the sync state across and the new " +
        "one continues where the old one stopped -- see the next answer.",
    "I am moving to a new phone. How do I take my history with me?" to
        "Settings -> Backup & restore -> \"Save a backup\". It writes a small file holding the " +
        "record of what has already been sent, plus your preferences; pick anywhere you like to " +
        "put it, and get it to the new phone however you normally move a file. On the new phone, " +
        "install the app and use \"Restore from a backup\" in the same place before your first " +
        "sync -- or, on that very first screen the app shows you, \"Moving from another phone? " +
        "Restore from a backup\" does the same thing without waiting for Settings. Your chats " +
        "themselves are not in that file and do not need to be: they are already " +
        "in your mailbox, which is the archive. What the backup saves you is a second copy of all " +
        "of them landing there. Your mail password is deliberately not included, so the new phone " +
        "asks for it once. Restoring merges rather than replaces, so a restore onto a phone that " +
        "has already synced something keeps both sides. Restoring the same backup twice does " +
        "nothing the second time. A backup made by a newer version of the app is refused " +
        "(\"Update this device first, then restore\"), and a file that cannot be read is refused " +
        "with a sentence and changes nothing. The file ends in .cmsbackup. You will still need to " +
        "re-import the export files you want to keep syncing from, and to choose the watched " +
        "folder again in Settings -> Advanced. Restoring during first-run setup goes straight to entering your app " +
        "password and then Home, skipping the rest of the welcome steps -- and either way, the " +
        "app shows what came back and what you still need to redo, right under the restore " +
        "button.",
    "What happens if I reinstall the app or reset my device?" to
        "Your chats are safe either way: they are in your mailbox, and nothing that happens on this " +
        "phone can take them out of it. What a reset, an uninstall or \"Clear data\" destroys is the " +
        "record of what has already been sent -- and without that record the app mails every chat a " +
        "second time, into a mailbox that has no way to tell the copies apart. Android's own " +
        "backup may bring the record back, depending on your phone and settings, but do not rely " +
        "on it. Settings -> Backup & restore -> " +
        "\"Save a backup\" writes the same record to a file you keep yourself -- the only route " +
        "whose timing is up to you. Keep a recent one. Your mail password is in neither: it never " +
        "leaves this phone's Keystore, so you enter " +
        "it once after any restore.",
    "The sync said some media was \"too large to email\"." to
        "Every provider caps how big one email can be — 25 MB at Gmail and Yahoo, 20 MB at " +
        "iCloud. A busy day is split across several emails to stay under that, so you'll almost never " +
        "notice. What can't be split is a single file, usually a long video, that's bigger than the " +
        "whole cap on its own — no email anywhere can carry it. The message itself is still archived " +
        "(text, sender, time, its place in the conversation) and the email shows a note in the video's " +
        "place naming the file and its size. The video isn't lost: it's still in the WhatsApp export " +
        "you imported, and still on your phone. It will be left out on every future sync too, which is " +
        "why the sync summary names it. One surprise worth knowing: a 20 MB video doesn't make a 20 MB " +
        "email — email can't carry raw files, so everything is re-encoded on the way out and grows by " +
        "about a third. The practical ceiling for one file is around 18 MB on a 25 MB provider.",
    "Where do I see everything about one chat?" to
        "Tap the chat in the chats list. Its own screen shows when it last synced, how many messages " +
        "have gone out, whether a mail thread already exists for it and which export file it came " +
        "from — with the same three actions on it: sync just that one chat, reset it, or " +
        "delete it from the list. \"Sync just this chat\" runs a normal sync limited to that " +
        "one chat instead of everything waiting in the inbox.",
    "I want to re-do a chat from scratch. What does Reset do?" to
        "It clears this app's local record of what's been synced for that chat. It does NOT delete " +
        "anything already in your mailbox — this app can only add mail, never remove it. The next " +
        "sync therefore files a fresh copy of the whole chat into a brand-new thread, so if the old " +
        "mail is still there you end up with two copies. That's why Reset asks you to clear the " +
        "chat's folder first, and to confirm you've done it. On Gmail, deleting the label is not " +
        "enough: the messages stay in All Mail. Open the label, select every conversation, delete " +
        "them, then empty the Bin. Reset does not bring the export file back: export the chat " +
        "again from WhatsApp and share it to this app, and the next sync files it fresh. " +
        "The Chats screen also has a menu (the \"More\" button) with \"Reset all chats...\", which does the " +
        "same for every chat in one step: it clears what the app remembers about each chat's sent messages " +
        "and thread, and keeps the chats in your list, their cutoff dates, sender choices, same-chat links " +
        "and answers, and your settings. All chats or none are reset, and no mail is sent. If any mail is " +
        "already archived it shows the count and tells you to delete that mail first (the same steps as " +
        "above), asks \"Have you already deleted that mail?\" and then asks you to type RESET (capitals, " +
        "nothing else) before the \"Reset all chats\" button works; with nothing archived, one confirmation " +
        "is enough. Afterwards export each chat again from WhatsApp and share it to the app. While a sync is " +
        "running both this item and each chat's own Reset button are off and say \"A sync is running\"; the " +
        "item is hidden when there are no chats.",
    "I removed a chat from the list by mistake." to
        "\"Delete from list\" removes the chat from this app's list and forgets which of its " +
        "messages were already archived. It does not delete anything from your mailbox, so your " +
        "emails are safe. But if you ever import that export again, the app has no record of " +
        "what it already sent and files a second copy of every message, unless you first delete " +
        "the old mail in your mailbox. To send a chat again on purpose, use Reset instead: it " +
        "asks you to clear the mailbox folder first. The button is off while a sync is running.",
    "A chat is waiting for my answer. What is \"Is this the same chat?\"" to
        "When you share an export whose chat looks like one you already archived under another " +
        "name, the app holds the file in the queue and asks \"Is this the same chat?\" instead of " +
        "mailing everything a second time by mistake. Home marks the held file \"Waiting for your " +
        "answer\" with an \"Answer now\" button, and a background check posts a notification titled " +
        "\"A chat is waiting for your answer\". \"Yes, same chat\": it carries on as that chat, " +
        "nothing already archived is sent again, and the mailbox folder is renamed to the new " +
        "name. \"No, keep separate\": it is kept as a separate chat, its whole history is mailed " +
        "again, and you are not asked about that pair again. \"Ask me later\", or the Back button, " +
        "leaves it waiting. It stays hidden if you turn the phone, and comes back the next time you open the app. Tapping outside the box does nothing. If the answer cannot be saved " +
        "you will see \"Couldn't save your answer. Please try again.\" and can answer again. A held " +
        "export is not synced until you answer.",
    "Two different chats ended up in one mailbox folder. Why, and what can I do?" to
        "Versions up to 3.0.9 told chats apart only by the Latin letters and digits in their names. Two chats whose names differ only in an emoji, in letters of another script such as Hindi, or in a year in brackets such as (2024), were taken for one chat. Newer versions keep them apart. Only a short number at the end, such as (1) or (12), is still read as a second copy of the same file, so two chats that differ only in that are filed together: give one of them another name in WhatsApp before you export it. If an export could be a renamed chat, the app asks \"Is this the same chat?\". Chats that were already filed together stay together. To separate them, open that chat, use Reset, clear its old mailbox folder as the app asks, and share a fresh export of each chat.",
    "A chat asks \"Add missing messages?\". What is that?" to
        "New messages in an export go out as usual, unless one may already be filed (see below). But an export can also hold older messages the app never filed: ones from before the archive starts, or gaps in between (for example when the first export was made without media). The app cannot delete mail, so it never adds those by itself. Photos and files from an export in another language can be among them: earlier versions filed such a message without its photo, and adding it files it a second time, now with the photo. It asks once per chat, \"Add missing messages?\", and shows two counts, \"Before the archive starts\" and \"Missing in between\". If some messages may already be filed, for example with different wording or at another time after a time zone change, an unticked box \"Also add N that may already be filed\" appears; tick it only if you accept possible duplicates. \"Add them\" adds the counted messages (and the boxed ones only if ticked). While both counts are 0 and the box is not ticked, \"Add them\" is greyed out. \"No, skip\" leaves them out for good and the app does not ask again. \"Ask me later\", or the Back button, stores nothing and keeps the export waiting; Home marks it \"Waiting for your answer\" with an \"Answer now\" button, and a background check posts a notification titled \"A chat is waiting for your answer\". Tapping outside the box does nothing. Messages before your cutoff date are never counted. Nothing older is sent before you answer. To change your mind after \"No, skip\", open the chat and tap \"Ask again\" beside \"Skipped messages: N\". The app asks again at once if that export is still in the queue, and otherwise the next time it meets those messages. That button is off while a sync is running.",
    "What does \"Cancel sync\" do?" to
        "On the sync progress screen, \"Cancel sync\" asks the app to stop. It stops between " +
        "emails, so the one being sent finishes first. Whatever has already reached your mailbox " +
        "stays there and is recorded, so a later sync sends only what is still missing and " +
        "nothing twice. A file that had not finished stays in the queue. The result then reads " +
        "\"Sync stopped\", Home shows \"Last sync stopped by you\", and it is not counted as a " +
        "failure. Backing out of the progress screen is not the same thing: the sync keeps " +
        "running in the background.",
    "The sync said an export could not be read and was kept." to
        "The result begins with a line such as \"1 export could not be read and was kept - see " +
        "Sync log\", or, for a file moved aside, \"1 export could not be read and was moved out " +
        "of the queue to Cannot be read on Home - Remove clears it\". The notification alerts " +
        "you. Nothing was sent from a file that could not be read at all. If only some messages " +
        "in an export have a date or time the app cannot read, the result begins with a line " +
        "such as \"370 of 600 messages could not be read. The export was kept: see \"Cannot be " +
        "read\" on Home.\"; the other messages were sent, and the export is kept instead of " +
        "deleted (or, while \"Add missing messages?\" is open for that chat, it stays in the " +
        "queue first). An export whose chat text could not be read, or " +
        "that reads as zero messages, is moved out of the queue to a \"Cannot be read\" list on " +
        "Home and on the Sync queue screen, and the result says so. For a zero-message export " +
        "the log says \"no messages found - moved to Cannot be read\". Some languages write dates the app would misread; such an export is refused and kept, and nothing is sent from it. The log then says \"the dates in this export do not make sense - moved to Cannot be read\". Remove there clears it, and sharing a good copy with the same name queues " +
        "it fresh. Any other file that could not be handled stays in the queue, and the result " +
        "says \"was kept - see Sync log\". An export made on an iPhone, or with WhatsApp in some " +
        "other languages, reads as zero messages. Check that you exported the chat itself as a .txt or " +
        ".zip, open Settings -> Troubleshooting -> Sync log for the reason, then remove the " +
        "file (with its X in the queue, or Remove in the list) and import a fresh export.",
    "Some messages in my mailbox have day and month exchanged." to
        "Versions up to 3.0.9 could take the month for the day when a chat was exported on a phone that writes the month first (such as English (United States)) and nothing early in the export settled it. Messages from the 13th or later of a month were then left out. Newer versions work it out from the whole export. What is already in the mailbox stays as it is and is not sent again; the messages that were left out come with the next export of that chat, some of them after the question \"Add missing messages?\". To have the whole chat filed with the right dates, use Reset on that chat, clear its old folder in the mailbox and export again.",
    "What notifications does the app show?" to
        "While a sync runs, a progress notification keeps it going in the background. When it " +
        "finishes, a \"Sync results\" notification says, for example, \"Sync complete - 12 " +
        "message(s) synced\". A plain success, or a sync you stopped yourself, is quiet; a failure " +
        "or a kept export alerts. If a background check holds an export for the same-chat " +
        "question, \"A chat is waiting for your answer\" appears. If the watched folder holds an export over 600 MB, " +
        "which a sync cannot read, a notification says how many were skipped, once until the " +
        "set changes. If the watched folder can no longer be read, a quiet notification says so once, " +
        "until the folder reads again. None of them carries a chat name. " +
        "On Android 13 or newer you may be asked to allow notifications; if you decline, syncing " +
        "still works but you will not see these.",
    "I am switching to the F-Droid build. What do I do?" to
        "The F-Droid build is not available yet: inclusion is in review. These are the steps for " +
        "when it is. F-Droid signs the app with its own key, so Android will not install it over the GitHub " +
        "or store build: you must uninstall the old app first, which deletes the record of what " +
        "has already been sent. Without that record the new app mails every chat a second time. " +
        "So: (1) in the old app, Settings -> Backup & restore -> \"Save a backup\", and choose " +
        "Downloads or a cloud folder, not the watched folder; the file ends in .cmsbackup and the " +
        "screen shows a dated line when it is done. (2) Have your app password ready. (3) " +
        "Uninstall the old app in Android settings. (4) Install the F-Droid build. (5) On the " +
        "first screen tap \"Moving from another phone? Restore from a backup\" and pick the file. " +
        "(6) Enter your app password once, then choose the watched folder again in Settings -> " +
        "Advanced; both are listed under \"Not restored\". The backup holds the sent record, per- " +
        "chat cutoff dates and your preferences, not the password, the watched folder or your " +
        "export files. Android's own system backup may help on some phones, but do not rely on " +
        "it. If you already uninstalled without a backup, your chats are still in the mailbox; " +
        "the first sync sends them again, so delete the duplicates or set a cutoff date for each " +
        "chat first. The full steps are in docs/switching-to-fdroid.md in the project repository.",
    "Which Android versions does the app need?" to
        "Android 11 or newer, on a 64-bit ARM phone, which covers nearly every current phone. " +
        "Phones on Android 7 to 10 stay on version 2.2.0.",
    "The times on some messages look off." to
        "WhatsApp exports don't include a time zone, and WhatsApp writes every time in the phone's " +
        "present time zone. So after the phone's time zone changes, times in a new export can appear " +
        "shifted, also for old messages. That's a limitation of the export format, not a bug in the " +
        "app. The app recognises messages it already filed under the old time, and asks you when it " +
        "is not sure.",
    "Can I keep a copy of my chat list?" to
        "Yes — export the chat list as a CSV from the chats screen and share or save it wherever " +
        "you like. It lists every chat the app knows about with its last run and status.",
    "What can't this app do?" to
        "It can't read your existing mail, send email on your behalf, or keep syncing live in the " +
        "background continuously — each sync is a one-time pass over whatever's waiting in the " +
        "inbox. It also can't remove anything from your mailbox, which is why some answers above " +
        "ask you to clear a folder by hand. It can't read exports made on an iPhone, and it links " +
        "photos and files to their messages only when WhatsApp was set to one of the languages listed " +
        "under \"How do I export a chat from WhatsApp?\".",
    "Can I run the setup walkthrough again?" to
        "Yes — Settings -> Troubleshooting -> \"Run setup again\" reopens it. Nothing is cleared unless " +
        "you choose to change it: an existing mailbox, watched folder or interval is left exactly " +
        "as it is unless you complete a new step that changes it, and mail setup offers \"Keep " +
        "current mailbox\" if one is already connected.",
)

// Bare hostnames as they appear in the answers above. Written out rather
// than matched with a URL regex: there is exactly one link in this FAQ, an
// answer that invites the reader to go and check the source, and a regex here
// would be a general-purpose linkifier standing in for a single known string.
internal val FAQ_LINKS = mapOf(
    "github.com/harshalambani/ChatMailSync" to "https://github.com/harshalambani/ChatMailSync",
)

/**
 * UX-15: every in-app Settings path in the answers is a link, and the path text
 * itself is the link. A link only NAVIGATES: it opens the screen the path ends
 * at (Sync log, Your messages) or the screen that holds the named row, and never
 * runs an action or changes a setting. "Run setup again" therefore opens
 * Troubleshooting, never the first_run walkthrough. Back returns to Help.
 * One separator style, " -> ", everywhere. The Android system paths
 * (Settings -> Apps, Settings -> Battery) are not in the app and are not here.
 */
internal val HELP_PATH_LINKS = mapOf(
    "Settings -> Advanced -> Chunk size" to "advancedSettings",
    "Settings -> Advanced -> Watched folder" to "advancedSettings",
    "Settings -> Advanced -> Cutoff date" to "advancedSettings",
    "Settings -> Advanced" to "advancedSettings",
    "Settings -> Troubleshooting -> Sync log" to "syncLog",
    "Settings -> Troubleshooting -> \"Run setup again\"" to "troubleshooting",
    "Settings -> Backup & restore -> \"Save a backup\"" to "backupRestore",
    "Settings -> Backup & restore" to "backupRestore",
    "Settings -> Mail account" to "mailAccount",
    "Settings -> Your messages" to "me",
)

/** Android's own Settings paths, named in answers but not part of this app. */
internal val HELP_SYSTEM_PATHS = listOf(
    "Settings -> Apps",
    "Settings -> Battery",
)

/**
 * An answer with its known links made tappable: the web address, and the
 * in-app paths of [HELP_PATH_LINKS] (each reports its route to [onOpenRoute]).
 *
 * The FAQ entries stay plain strings -- they are compared question-for-question
 * against docs/user-guide.md by tests/test_faq_parity.py, and an
 * AnnotatedString in the table would put Compose markup into text that the
 * other surface has to match.
 */
internal fun linkify(
    text: String,
    onOpenRoute: (String) -> Unit = {},
    pathColor: Color = Color.Unspecified,
): AnnotatedString = buildAnnotatedString {
    var rest = text
    val keys = FAQ_LINKS.keys + HELP_PATH_LINKS.keys
    outer@ while (rest.isNotEmpty()) {
        // Earliest occurrence wins, and on a tie the longer text, so
        // one that is a prefix of another cannot take the match off it.
        val hit = keys
            .map { it to rest.indexOf(it) }
            .filter { it.second >= 0 }
            .minWithOrNull(
                compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.length },
            )
        if (hit == null) {
            append(rest)
            break@outer
        }
        val (shown, at) = hit
        append(rest.substring(0, at))
        val route = HELP_PATH_LINKS[shown]
        if (route == null) {
            withLink(
                LinkAnnotation.Url(
                    FAQ_LINKS.getValue(shown),
                    TextLinkStyles(
                        style = SpanStyle(textDecoration = TextDecoration.Underline),
                    ),
                ),
            ) { append(shown) }
        } else {
            withLink(
                LinkAnnotation.Clickable(
                    tag = route,
                    styles = TextLinkStyles(
                        style = SpanStyle(color = pathColor, textDecoration = TextDecoration.Underline),
                    ),
                    linkInteractionListener = { onOpenRoute(route) },
                ),
            ) { append(shown) }
        }
        rest = rest.substring(at + shown.length)
    }
}

/**
 * UX-09: the one question that carries a drawing under its answer. Kept as a side
 * lookup, like [FAQ_LINKS], so the FAQ entries stay plain strings for the
 * question-for-question parity check against docs/user-guide.md.
 */
internal const val FAQ_MAILBOX_QUESTION = "Where do my chats show up in my mailbox?"

internal fun faqHasMailboxIllustration(question: String): Boolean = question == FAQ_MAILBOX_QUESTION

internal const val MAILBOX_ILLUSTRATION_DESCRIPTION =
    "Example: a WhatsApp folder in your mailbox with one folder per chat"

/** Placeholder names only; every line the drawing shows. */
internal val MAILBOX_ILLUSTRATION_LINES: List<String> = listOf(
    "Your mailbox",
    "Inbox",
    "\u25BE WhatsApp",
    "\u25B8 Meera Iyer",
    "\u25B8 Family Group",
    "\u2709\uFE0E Meera Iyer \u00B7 12 Nov",
    "[photo] 14 messages",
)

/**
 * UX-10: the envelope (text-style glyph) renders tiny in the fallback font, so the
 * first character is drawn larger; the visible wording is unchanged.
 */
internal fun mailboxEnvelopeLine(line: String): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontSize = 1.5.em)) { append(line.substring(0, 2)) }
    append(line.substring(2))
}

/**
 * A small, unbranded mailbox drawn from theme colours so one drawing serves light
 * and dark. No provider look, logo or name.
 */
@Composable
internal fun MailboxIllustration(modifier: Modifier = Modifier) {
    val lines = MAILBOX_ILLUSTRATION_LINES
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(12.dp)
            .clearAndSetSemantics { contentDescription = MAILBOX_ILLUSTRATION_DESCRIPTION },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(lines[0], style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(lines[1], style = MaterialTheme.typography.bodyMedium)
        Text(lines[2], style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        Text(lines[3], style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 20.dp))
        Text(lines[4], style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 20.dp))
        // UX-10: outline, not outlineVariant, so the rule shows in dark mode.
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Text(mailboxEnvelopeLine(lines[5]), style = MaterialTheme.typography.bodyMedium)
        Text(
            lines[6],
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp),
        )
    }
}

/**
 * One line of the FAQ, with its "Q" or "A" tag hanging in a fixed gutter so the
 * two halves of an entry read as a pair rather than as two paragraphs.
 */
@Composable
private fun QaLine(tag: String, text: String, style: TextStyle, onOpenRoute: (String) -> Unit) {
    Row {
        Text(
            text = tag,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            ),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .width(20.dp)
                .alignByBaseline(),
        )
        Text(text = linkify(text, onOpenRoute, MaterialTheme.colorScheme.primary), style = style, modifier = Modifier.alignByBaseline())
    }
}

@Composable
fun HelpScreen(
    onBack: () -> Unit,
    onOpenPrivacy: () -> Unit,
    backLabel: String = "Settings",
    onOpenRoute: (String) -> Unit = {},
) {
    Scaffold(
        // Zero, deliberately: MainActivity's Scaffold has already padded
        // this NavHost for the status bar and the bottom bars, and insets
        // are not consumed by being turned into padding -- so a screen
        // Scaffold left on the default reserves the same strips a second
        // time. That silently cost about a row and a half of list height
        // on every screen, which is how two exports ended up below the
        // fold on the import picker.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatMailTopBar(
                title = "Help & FAQ",
                backLabel = backLabel,
                onBack = onBack,
            )
        },
    ) { padding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(20.dp)
                .fadingEdges(scrollState, MaterialTheme.colorScheme.background)
                .verticalScrollbar(scrollState)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            FAQ.forEachIndexed { index, (question, answer) ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    QaLine("Q", question, MaterialTheme.typography.titleSmall, onOpenRoute)
                    QaLine("A", answer, MaterialTheme.typography.bodyMedium, onOpenRoute)
                    if (faqHasMailboxIllustration(question)) {
                        MailboxIllustration(modifier = Modifier.padding(start = 20.dp))
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            // Second way in. The policy also sits in Settings, but someone
            // looking for what the app does with their data looks under Help
            // at least as readily -- and one buried entrance was enough for a
            // store reviewer to miss it entirely.
            TextButton(onClick = onOpenPrivacy) { Text("Privacy policy") }
        }
    }
}

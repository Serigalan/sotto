# Architecture

## Modules

```
app ── ui ── kompakt-kit
 │
 ├──── core ── store
 │      ▲  ▲
 ├── signal └── calls
 │    │           │
 │  protos,     RingRTC
 │  libsignal
```

| Module | What it does | What it must not know |
| --- | --- | --- |
| `app` | Start, navigation, the background service, notifications, the key of the database. The only one that knows all others. | RingRTC, the wire format |
| `ui` | Every screen, made with the Kompakt Kit. A screen gets a state and reports what was tapped. | everything but the kit |
| `core` | What happens: filing what arrives, sending, work that is done later or again. | Android, libsignal |
| `store` | The database (SQLDelight) and the model of what is kept in it. | Android, libsignal |
| `signal` | The only door to libsignal: connection, encryption, groups, profiles, files, backups. Turns `core`'s `Content` into the wire format and back. | Android |
| `calls` | Calls with RingRTC. | libsignal |
| `protos` | Signal's wire format, unchanged and under its own licence (AGPL-3.0). | |

`./gradlew rules` checks these boundaries, that every file names its licence, and that no file grows beyond 500
lines. The release is shrunk by R8, which the tests do not see: what native code or reflection finds by its name has to be
kept in `app/rules.pro`. For the libraries with native code, building a release fails if it lost any of them. `store`, `core` and `signal` run without Android, so their tests need neither a phone nor an emulator.

## How a message arrives

1. The envelope is written to the inbox.
2. Only then the server is told that it arrived, and forgets it.
3. In **one transaction** it is opened, what is in it is filed, and it is taken out of the inbox. The state of the
   encryption is in the same database, so if the app ends in between, all of it is taken back and done again.
4. After that the rest of the app hears of it: the screen, a notification, a receipt.

## How something is sent

What the user does is written down together with a piece of **work** (`Work`), again in one transaction. `Jobs`
does the work once there is a connection. Work of one lane, such as one chat, is done in order; lanes run side by
side. What fails is tried again with growing pauses, or after the time Signal asks for. Uploads, downloads,
profiles, groups and the account's storage go the same way, so there is one place that knows about trying again.

A message counts as sent once it reached everyone; for each recipient it is kept how it fared. The state of the
encryption is saved before anything encrypted with it leaves the phone.

Some things are kept on Signal's servers and nowhere else: who is in a group and what it is called, our profile, our
username. Changing them works at once or not at all, so they do not go through the list. The interfaces for them are in
`core` (`GroupEditing`, `ProfileEditing`, `Finding`, `SafetyNumbers`); the page that asks waits and says what went wrong.

## People and addresses

Someone is written to by their **account** (the ACI). Of someone who was only found by phone number, Signal tells no
more than what it keeps for the number (the PNI), so that is written to instead. When they answer, their phone proves
which account the number belongs to, and from then on there is only the account. `person` in `core` sees to it that all
of this stays one row, and one chat.

A message to a group is encrypted once and sent once (`GroupPost`): every member's devices get a key of ours for the
group before. Where that is not possible, for lack of the server's word that we are in a group together or with
someone who has to be asked for keys first, it goes to each of them alone. When someone leaves, the group gets a new
key.

## What the account shares between its devices

Contacts, groups, pins and a few settings stand encrypted in the account's storage. What is changed here is noted in the
table `unsaved` and shows at once; a piece of work then reads what stands there, changes only the records concerned, and
writes them back, again and again if another device was faster. Fields this version does not know stay as they are.

## What is kept, and how

- The database is encrypted with SQLCipher. Its key is random and wrapped by the Android Keystore.
- Files lie encrypted in the form in which Signal sends them, each with a key of its own (`MediaFiles`): what was
  loaded stays as it came, what is sent goes as it is, and a backup copies files instead of encrypting them again.
  A file is only opened in memory, never written to the disk in plain, unless the user saves it or opens it with
  another app.
- Nothing is stored in the words of the interface. An event is kept as what happened (`Event`) and put into words
  when it is shown, so the language can change at any time.
- People are rows of their own; messages, mentions and reactions refer to them, so a new name shows everywhere.

## Screens

All of them come from the [Kompakt Kit](https://github.com/Serigalan/kompakt-kit). Below the header there is room
for **seven rows**, and every row of a list or a menu is a seventh of that high on every screen, so a page without
anything else is filled. A button at the foot (`FootButton`) takes the room of one row, so six are shown above it;
whatever else takes room, such as a search field, leaves fewer rows, never lower ones. Menus have no headings between
their rows: what belongs together gets a page of its own. `Rows` and `Menu` in `ui` see to all of this, so no screen
has to.

A **screen** (`ui`) is a function of its state: `…Ui` says what it shows, `…Actions` what was tapped. A **page**
(`app`) makes that state from the database with `live`, which reads again whenever one of the tables changed, and
does what was tapped. `Nav` holds the pages one can go back to. A page is only shown once its state is there, since
on e-ink it can be seen when something is drawn twice; for the same reason nothing is animated, no cursor blinks,
and what changes for a moment only, such as a short gap in the connection, is not shown at all.

## Calls

`Calling` in `core` is one queue: what the user taps, what other phones say and what the engine reports are dealt with one
after the other, so nothing can happen in the middle of something else. What takes its time goes on beside it and comes
back into the queue. The engine is behind an interface (`CallEngine`): `RingRtc` in `calls` is Signal's library, and in the
tests a toy says and hears the same things in the same order, so that whole phones can call each other there with
everything real but the sound.

Only sound is sent and asked for. A call has a page of its own outside of the chats (`CallActivity`), because it also
shows while the phone is locked; there it is answered by pulling, not by tapping. `CallAlerts` rings and brings it to the
display, `CallAudio` decides where the sound comes from, and `CallService` is what Android wants to see for a microphone
that stays open.

A call with a link (`CallLinks`) is known to Signal's servers only by what follows from the key in the link. Its name and
who has to be let in are kept there, encrypted; the list of our links is shared between our devices like contacts are.

## Histories and backups

A history in Signal's own format has three uses: a new device takes over the messages of the main one with it, the main
device hands them on that way, and every backup is one. `ToArchive` turns the database into its entries, `FromArchive` is
the way back; what is here already is left alone, so a history can be read again after a break, or into a phone that is in
use. `Archiver` has Signal's own library look at every entry before it is written. One it does not agree with is left out
and counted, because other apps would refuse the whole file for it. Not kept here, and so missing in a history written by
Sotto, are stickers, payments and gifts, and what a message said before it was edited.

Backups come in two kinds, behind two interfaces in `core`:

- **In a folder** (`LocalBackups`), laid out as Signal's app for Android does it, so that each can read those of the
  other. The files of messages lie beside the history and are only copied. Of the backups in a folder only those written
  by Sotto are ever removed; an empty file named `sotto` tells them from others.
- **With Signal** (`SignalCloud`), without files, and only from the main device. The server does not learn whose it is. A
  secret from a vault that changes with every backup goes into the key, so an old one that somebody got hold of cannot be
  opened later on, not even with the recovery key.

`Backups` in `core` decides when one is written: at night, and with Signal over Wi-Fi if possible. A folder is an interface
too (`Folder`), so all of this is tested with real files; on the phone Android's picker is behind it (`ChosenFolder`).

## The main device

An account has one main device and others linked to it. Whoever has the recovery key may register the account anew, without
a code by text message; that is how a linked Sotto becomes the main device (`MainDevice`). The keys of the account stay the
same, so nobody's safety number changes, but all other devices are gone then, and Signal forgets the profile, which is told
again right after. The new keys are written down before the request: if its answer gets lost, it is asked again with the
same ones once the connection finds out that the old device is no longer known.

`OtherDevices` lets others in, hands them the history, answers what they ask for and shows them out. A new device loads the
files of messages from Signal, which keeps them for 45 days; older ones are brought there again before the history is
written. Whoever does not want to wait for that can call it off, and the new device is told that nothing is to come.

The main device hands over its history only to a device that is just being linked. So a phone that is linked already links
once more to get it (`Provisioning`): it goes on with its chats as a new device, and takes the one it was off the account.

## Staying connected

The Kompakt has no push service. `ConnectionService` keeps the app alive while it is linked, and `Connection` asks
the server for a sign of life every 30 seconds while the app is in view and every four minutes while the phone
sleeps, woken by an exact alarm (`AndroidPower`). *Settings → Account → Connection* tells how that goes, with a log
that says nothing of people or messages.

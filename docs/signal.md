# How Signal works, as far as Sotto needs to know

What follows was put together from Signal's libraries, their documentation and the behaviour of its servers. It is meant
for whoever has to find out why something does not work. Where a part of Sotto is named, it is in the module `signal`
unless another one is given.

## Names and keys

- An **account** is named by its ACI, a random UUID. A **phone number** has a UUID of its own, the PNI, by which someone
  can be written to who was only found by number. On the wire an ACI is 16 bytes, a PNI 17 with a 1 in front.
- Both have an identity key. Every device leaves with the server, for each of the two, a signed key that is renewed every
  other day, a last-resort key for the time after quantum computers, and a hundred keys of each kind that are used once
  (`KeyKeeper`). Whoever writes first fetches one set per device (`Sessions`).
- A device has a **registration number**. A session made for another one is stale; the server says so when a message is
  handed over for devices that are missing, gone or stale, and it is encrypted anew (`PostOffice`).
- The **profile key** (32 bytes) opens the profile. From it follows the access key with which someone may be written to
  without saying who writes. It goes along with every message, and is learnt that way.
- The **recovery key** (64 letters and digits) is the root of what the account keeps with Signal: its storage, its
  backups, and what proves whose account it is when it is registered anew.

## Messages

- An envelope says for whom and when, and what kind of encryption is inside. In a **sealed** one the sender is only known
  after opening it, from a certificate the server issues for a few days; the certificate names the device as well.
- Inside is a `Content`, filled up with zeros after a 0x80 so that its length says less.
- A message is named by its author and the time on the author's clock, in milliseconds. So no two may have the same time
  (`Times` in `core`). Edits have a time of their own and name the one before.
- Our own devices are told of everything we send, read and answer, by a `SyncMessage` (`SyncToWire`, `SyncFromWire`).
- Who cannot open a message sends back what libsignal gives them for that, and gets it once more over a new session.

## Groups

The server keeps a group encrypted with keys that follow from its **master key**, which is only in messages and links. It
does not learn who is in it: whoever changes something shows a proof instead of a name (`GroupServer`). A change is a list
of actions for the next revision; when someone else was faster, it is made again for the new state (`GroupEditor`). With
every state the server hands out endorsements for a day or so. With those, one message can be sent to all members at once,
encrypted with a key of ours that each member's devices got before (`GroupPost`).

Whoever changes a group tells the others with a message without text, which names the new revision and has the signed
change with it; of a group just made it comes as revision 0 and without a change. For each member the server knows the
revision they came in with. That is how the message is told that brought us in, no matter whether our account's storage
had told of the group before (`adopt`).

## What the account keeps with Signal

- **Storage** (`AccountStorage`): contacts, groups, settings and pins, each a record encrypted with a key of its own,
  and a manifest that lists them. A write names the version it changes; 409 means that another device was faster.
- **Profile**: name and text about oneself, encrypted with the profile key and kept under a version that follows from it.
- **Username** (`ProfileEditor`): the server only knows a hash. A link to it holds 32 bytes that open the name, and 16
  under which the server keeps it. After registering anew the same name is taken again without having it kept first, or
  the link would change.
- **Files** (`Files`): AES-256-CBC with an HMAC behind it, filled up to one of few sizes. Uploading takes a form from the
  chat server. Server 3 takes the file at once, server 2 names an address for it first. They are gone after 45 days.

## Linking

The new device shows a code with a key and an address (`sgnl://linkdevice?uuid=…&pub_key=…&capabilities=…`). The main device
sends the keys of the account there, encrypted with that key, together with a code by which the new one registers. With
`backup5` among its abilities the new device can take over a history: the main device gives it a one-time key, uploads the
file and tells the server where it is (`Provisioning`, `History`; from the other side `OtherDevices`).

What a device says it can do counts for the account. Some abilities the account only has while all its devices do.

## Registering anew

With the phone number and a password that follows from the recovery key, an account can be registered without a code by text
message. All devices are gone then, and so are the profile and the messages that were not fetched yet. If the account has a
**registration lock**, the server answers 423 to a request without what opens it, and lets none of the old devices in until
it gets it; that follows from the recovery key too, and is sent with a second request. It is not sent with the first one,
because an account without a lock would have one afterwards.

## Histories

A history is a `BackupInfo` and then one `Frame` after the other, each with its length before it, zipped, encrypted with
AES-256-CBC, with an IV in front and an HMAC behind. Whoever is named by something comes before it. The time of the last edit
is the time of a message there, and the versions before are listed in it.

- In a **folder**: `SignalBackups/signal-backup-<UTC>/{metadata,main,files}` and `SignalBackups/files/<xx>/<name>`. The name
  of a file is the SHA-256 of the hash of its content and its key. `metadata` holds the identifier of the backup, encrypted
  with a key that follows from the recovery key.
- **With Signal**: before the encrypted part stand `SBACKUP`, a 1, and a note for the vault (SVR-B). The vault gives out the
  secret that belongs to the note, and only that of the latest backup. The main device names the backup once, by a request
  that hides it; the passes it gets for that show that somebody may have a backup, but not who. Everything else is asked
  without a name.
- Nothing that disappears within 24 hours belongs into a backup.

## Calls

The messages of a call carry what RingRTC says, unread. Routes come from the chat server as relays with a password for a
short time. In a group the server for calls wants a proof of being in it, and a list of who else is, both without names it
could read. A call with a link is kept there under a number that follows from the key in the link.

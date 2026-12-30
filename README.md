# Sotto

A Signal client for the [Mudita Kompakt](https://mudita.com/products/phones/mudita-kompakt/), made for its
E Ink screen: black and white, calm, and turned a page at a time.

Sotto is **unofficial**. It is not made, endorsed or supported by Signal or by Mudita.

<p>
<img src="docs/pictures/chats.png" width="19%" alt="The list of chats: seven rows fill the page, unread ones have a dot and are bold">
<img src="docs/pictures/chat.png" width="19%" alt="A group chat with a line above the new messages">
<img src="docs/pictures/message.png" width="19%" alt="What can be done with a message">
<img src="docs/pictures/call.png" width="19%" alt="A call">
<img src="docs/pictures/backup.png" width="19%" alt="The settings of local backups">
</p>

> This is a rewrite from the ground up. Its tests say that it does what it is meant to, but it has hardly been used on a
> real phone yet. The app to use today is [Serigalan/still](https://github.com/Serigalan/still), which is replaced by this
> one once it has proved itself. How to move from there is in [docs/moving-in.md](docs/moving-in.md).

## How it is made

One language, Kotlin, on top of the library Signal publishes for its own Android app. What each part does, and
what it must not know about the others, is in [docs/architecture.md](docs/architecture.md). What Sotto is to do,
and how far it is, is in [docs/features.md](docs/features.md). How Signal itself works, as far as one has to know for that,
is in [docs/signal.md](docs/signal.md).

## Building

Needs JDK 21, the Android SDK (platform 37) and the Android NDK, which only strips debug symbols from Signal's
libraries.

```sh
git clone --recurse-submodules https://github.com/Serigalan/sotto.git
./gradlew check                  # tests, module boundaries, licence headers
./gradlew :app:assembleRelease   # signed with the debug key unless a key is given
```

The build reads these from its environment, all of them optional: `SOTTO_STORE_FILE`, `SOTTO_STORE_PASSWORD`,
`SOTTO_KEY_ALIAS` and `SOTTO_KEY_PASSWORD` for the signing key, `SOTTO_NDK` for an NDK outside the SDK's folder, and
`SOTTO_LABEL` for another name below the icon. The tests of the screens leave pictures in `ui/build/shots` and
`app/build/shots`.

## Licence

The source code is under the [Apache License 2.0](LICENSE). The folder [protos](protos) is the exception: it holds
Signal's description of its wire format, unchanged, under the AGPL-3.0.

A **built app** contains Signal's libsignal and RingRTC, which are under the AGPL-3.0. The app as a whole is
therefore distributed under the terms of the AGPL-3.0. [NOTICE](NOTICE) lists everything that is in it.

Sotto continues the idea of [Still](https://github.com/kongeskog/still) by kongeskog and of the fork that grew
out of it. It shares no code with Still; what was carried over from the fork was written by the owner of this
repository.

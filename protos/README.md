# protos

The files in `src/main/proto` describe Signal's wire format. They come **unchanged** from
[Signal-Android](https://github.com/signalapp/Signal-Android), at the release named in `VERSION`, and are
licensed under the **AGPL-3.0** (`LICENSE` in this folder), not under the Apache License of the rest of this
repository. `update.sh <tag>` fetches them again from another release.

Wire turns them into Kotlin when the app is built. Only the module `signal` uses them.

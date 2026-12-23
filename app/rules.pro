# SQLCipher calls its Java classes from native code by name.
-keep class net.zetetic.database.** { *; }
# So does Signal's library, and its own rules leave some of what it calls out: without this, registering anew would look
# for the fields of a key by names that are gone.
-keep class org.signal.libsignal.** { *; }
# Only needed for looking at logs of a release.
-keepattributes SourceFile,LineNumberTable

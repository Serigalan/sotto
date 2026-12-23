# SQLCipher calls its Java classes from native code by name.
-keep class net.zetetic.database.** { *; }
# So does Signal's library, and its own rules leave out some of what it calls: without this, a release cannot even show
# the code that links it to an account. The build checks that none of it is lost.
-keep class org.signal.libsignal.** { *; }
# Only needed for looking at logs of a release.
-keepattributes SourceFile,LineNumberTable

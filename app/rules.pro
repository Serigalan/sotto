# SQLCipher calls its Java classes from native code by name.
-keep class net.zetetic.database.** { *; }
# Only needed for looking at logs of a release.
-keepattributes SourceFile,LineNumberTable

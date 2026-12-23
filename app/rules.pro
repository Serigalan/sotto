# Native code finds classes, methods and fields by name. The build compares each release with what the native libraries in
# it say, see gradle/names.gradle.kts. RingRTC and SQLCipher bring rules of their own along that keep everything.
#
# The rules of Signal's library leave out some of what it calls. Without the first of these a release cannot even show
# the code that links it to an account. Unit is how it marks the end of a stream.
-keep class org.signal.libsignal.** { *; }
-keep class kotlin.Unit { *; }
-keep class kotlin.Pair { *; }
# Draws the outlines of shapes.
-keep class androidx.graphics.path.** { *; }

# Only needed for looking at logs of a release.
-keepattributes SourceFile,LineNumberTable

# The calling engine finds its Java classes by name.
-keep class org.signal.ringrtc.** { *; }
-keep class org.webrtc.** { *; }
-dontwarn org.signal.ringrtc.**
-dontwarn org.webrtc.**

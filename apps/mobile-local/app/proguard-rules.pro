# Media3 session service is referenced from the manifest only
-keep class com.rizetune.app.playback.PlaybackService { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

## NewPipeExtractor (YouTube JS player is run through Rhino)
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
# protobuf-lite reads message fields by name (YouTube playlist continuations) → keep generated messages intact
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn com.google.protobuf.**

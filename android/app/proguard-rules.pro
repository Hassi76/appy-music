# JNI entry points are looked up by name, and ONNX Runtime calls back into its own classes.
-keep class ai.onnxruntime.** { *; }
-keep class com.music.bitchord.playback.smart.MelSpectrogram { *; }
-keep class com.music.bitchord.playback.smart.TrackFeatures { *; }
-keep class com.music.bitchord.playback.smart.VocalSpectrogram { *; }

# Rhino runs YouTube's player script and binds classes reflectively.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-keep class org.schabi.newpipe.** { *; }
-keep class com.grack.nanojson.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn javax.annotation.**
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**

# JNI_OnLoad registers every method by name, so one stripped as "unused" would crash the app on launch.
-keep class com.riffforge.audio.NativeEngine { native <methods>; }

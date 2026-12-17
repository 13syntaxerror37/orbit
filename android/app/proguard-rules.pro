# JNA + UniFFI generated bindings use reflection.
-keep class com.sun.jna.** { *; }
-keep class uniffi.orbit.** { *; }
-dontwarn java.awt.**
# The CoMaps map engine calls into its Java classes from C++ (JNI).
-keep class app.organicmaps.sdk.** { *; }
-keep class org.chromium.base.** { *; }
-dontwarn com.google.android.gms.**

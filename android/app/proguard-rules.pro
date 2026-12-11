# JNA + UniFFI generated bindings use reflection.
-keep class com.sun.jna.** { *; }
-keep class uniffi.orbit.** { *; }
-dontwarn java.awt.**

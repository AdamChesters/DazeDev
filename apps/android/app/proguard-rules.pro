# JSch uses reflection for some algorithm implementations.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**

# Moonshine's Java facade is called from Kotlin and loads its bundled JNI library.
-keep class ai.moonshine.voice.** { *; }
-dontwarn ai.moonshine.voice.**


# JSch's Bouncy Castle classes are loaded by name and reference only parts of Bouncy Castle.
-dontwarn org.bouncycastle.**

# Android Gradle plugin 9 keeps a no-argument constructor only when a rule names it. Room 2.5 and
# WorkManager 2.9 arrive with Moonshine, create these classes by reflection at startup, and ship
# rules that name no members.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class * extends androidx.work.InputMerger { <init>(); }

# R8 optimization & obfuscation rules for RamDaemon Overlay
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# Keep JNI entry points and native method names
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Keep all app classes, ViewBinding, components, and data models intact
-keep class com.ramdaemon.overlay.** { *; }
-keepclassmembers class com.ramdaemon.overlay.** { *; }
-keep class com.ramdaemon.overlay.databinding.** { *; }

-dontwarn kotlinx.coroutines.**

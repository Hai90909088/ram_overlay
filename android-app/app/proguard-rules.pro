# R8 optimization & obfuscation rules for RamDaemon Overlay
-repackageclasses 'rd'
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# Keep JNI entry points and native method names
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.ramdaemon.overlay.RamDaemonClient {
    public static final com.ramdaemon.overlay.RamDaemonClient INSTANCE;
    native <methods>;
}

# Keep Android entry points declared in AndroidManifest.xml
-keep public class com.ramdaemon.overlay.RamDaemonApp {
    public <init>();
}
-keep public class com.ramdaemon.overlay.MainActivity {
    public <init>();
}
-keep public class com.ramdaemon.overlay.FloatingOverlayService {
    public <init>();
}

-dontwarn kotlinx.coroutines.**

# DSH Mobile release rules (single APK, IPC-only native plugins, no PathClassLoader).

# kotlinx.serialization: generated serializers and @Serializable models across all modules (narrowed for R8, AG-OPT-17).
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keepclassmembers class com.dsh.**$$serializer {
    *** descriptor;
}
-keepclassmembers class com.deepseek.dsh.**$$serializer {
    *** descriptor;
}
-keepclasseswithmembers class com.dsh.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.deepseek.dsh.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers @kotlinx.serialization.Serializable class com.dsh.** {
    <fields>;
    <init>(...);
    public static final ** Companion;
}
-keepclassmembers @kotlinx.serialization.Serializable class com.deepseek.dsh.** {
    <fields>;
    <init>(...);
    public static final ** Companion;
}
-keepclassmembers @kotlinx.serialization.Serializable enum com.dsh.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers @kotlinx.serialization.Serializable enum com.deepseek.dsh.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep,includedescriptorclasses class com.dsh.**$$serializer { *; }
-keep,includedescriptorclasses class com.deepseek.dsh.**$$serializer { *; }
-keepclassmembers class com.dsh.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.deepseek.dsh.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room generates implementations by name (Entity members accessed directly by generated DAO, AG-OPT-17).
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keepclassmembers @androidx.room.Entity class * {
    <fields>;
    <init>(...);
}
-dontwarn androidx.room.paging.**

# OkHttp platform hooks.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Native plugins communicate strictly over IPC Bound Service + DshUiSpec JSON (no DEX PathClassLoader).
# Keep only the IPC contract surface and serializable descriptors; let R8 shrink Compose/Kotlin/AndroidX.
-keep public class com.deepseek.dsh.plugin.nativesdk.** { public *; }
-keep interface com.deepseek.dsh.plugin.nativesdk.** { *; }
-dontwarn kotlinx.coroutines.debug.**

# WebView JS bridge (if any legacy callback remains).
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# HostProcessRunner reads process PID via reflection.
-keepclassmembers class java.lang.Process { *; }

# JGit (git in Files, FileCheckpoints, GitHubPush): JMX, GSS-API (Kerberos) and slf4j bindings are JVM-only.
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.ietf.jgss.**
-dontwarn org.slf4j.impl.StaticLoggerBinder
# Targeted JGit reflection/ServiceLoader rules instead of keeping all of org.eclipse.jgit.** (AG-OPT-17).
-keep class org.eclipse.jgit.nls.TranslationBundle { *; }
-keep class * extends org.eclipse.jgit.nls.TranslationBundle {
    public <fields>;
    public <init>();
}
-keep class org.eclipse.jgit.internal.JGitText {
    public <fields>;
    public <init>();
}
-keepclassmembers enum org.eclipse.jgit.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class * extends org.eclipse.jgit.transport.TransportProtocol {
    <init>();
}

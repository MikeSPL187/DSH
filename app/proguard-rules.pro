# DSH Mobile release rules (single APK, IPC-only native plugins, no PathClassLoader).

# kotlinx.serialization: generated serializers and @Serializable models across all modules.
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
-keep @kotlinx.serialization.Serializable class com.dsh.** { *; }
-keep @kotlinx.serialization.Serializable class com.deepseek.dsh.** { *; }
-keep,includedescriptorclasses class com.dsh.**$$serializer { *; }
-keep,includedescriptorclasses class com.deepseek.dsh.**$$serializer { *; }
-keepclassmembers class com.dsh.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.deepseek.dsh.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room generates implementations by name.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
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

# JGit (git in Files): JMX, GSS-API (Kerberos) and slf4j bindings are JVM-only.
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.ietf.jgss.**
-dontwarn org.slf4j.impl.StaticLoggerBinder
# JGit TranslationBundle fields are populated via reflection, services via ServiceLoader.
-keep class org.eclipse.jgit.** { *; }

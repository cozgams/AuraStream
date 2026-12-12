# AuraStream R8 / ProGuard keep & anti-reverse-engineering rules
-dontoptimize

# Strip verbose/debug/info Log statements from release bytecode
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Keep @Keep annotated classes and members
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# kotlinx.serialization runtime & generated serializers
-keepclassmembers class **$$serializer {
    *;
}
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# App data models serialized via kotlinx.serialization
-keep class com.aurastream.app.data.** { *; }

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class * implements androidx.startup.Initializer {
    public <init>();
    *;
}

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# org.json
-dontwarn org.json.**

# ViewModel & Profile Avatar enums kept safely under R8 release minification
-keep class com.aurastream.app.ui.AuraViewModel { *; }
-keep enum com.aurastream.app.ui.components.ProfileAvatarPreset { *; }
-keep enum com.aurastream.app.ui.components.ProfileAvatarColorPreset { *; }
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**
-dontwarn android.webkit.**


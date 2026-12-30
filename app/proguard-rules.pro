# AuraStream R8 / ProGuard keep & anti-reverse-engineering rules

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

# App data models serialized via kotlinx.serialization & enums (keep @Keep rules above intact; do NOT blanket-keep security/crypto classes)
-keep @kotlinx.serialization.Serializable class com.aurastream.app.data.** { *; }
-keepclassmembers enum com.aurastream.app.data.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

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

# Firebase AI Logic, Ktor Client, reCAPTCHA Enterprise & App Check (prevents R8 release crashes)
-keep class com.google.firebase.ai.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keep class com.google.firebase.appcheck.recaptcha.** { *; }
-keep class com.google.firebase.FirebaseApp { *; }
-keep class com.google.firebase.FirebaseOptions { *; }
-keep class com.google.firebase.components.ComponentRegistrar
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }
-keep class com.google.android.recaptcha.** { *; }
-keep class com.google.android.gms.tasks.** { *; }
-keep class com.google.android.play.core.integrity.** { *; }
-keep class io.ktor.** { *; }
-keep class * implements io.ktor.client.HttpClientEngineContainer { *; }
-keep,includedescriptorclasses class kotlinx.serialization.** { *; }
-dontwarn com.google.firebase.**
-dontwarn com.google.android.recaptcha.**
-dontwarn com.google.android.play.core.integrity.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**

# Jetpack Credential Manager & Google Sign-In (prevents R8 release provider stripping)
-keep class * implements androidx.credentials.CredentialProvider { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn androidx.credentials.**



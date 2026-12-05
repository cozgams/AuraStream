# AuraStream R8 / ProGuard keep & anti-reverse-engineering rules
-dontoptimize

# Strip verbose/debug/info Log statements from release bytecode
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Keep @Keep annotated classes and members (e.g., Firestore POJOs)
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

# App data models serialized via kotlinx.serialization or Firestore
-keep class com.aurastream.app.data.** { *; }

# Firebase AI Logic, App Check, reCAPTCHA Enterprise, Auth, Firestore & Ktor internals
-keep class com.google.firebase.ai.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keep class com.google.firebase.auth.** { *; }
-keep class com.google.firebase.firestore.** { *; }
-keep class com.google.android.recaptcha.** { *; }
-keep class io.ktor.** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    *;
}
-keep class * implements androidx.startup.Initializer {
    public <init>();
    *;
}
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
}
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.recaptcha.**
-dontwarn androidx.credentials.**
-dontwarn androidx.room.**
-dontwarn io.ktor.**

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

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val editionProp = (project.findProperty("aurastreamEdition") as? String)
    ?.trim()
    ?.lowercase()
    ?.takeIf { it == "public" || it == "personal" }
    ?: "personal"
val isPublicAdsEdition = editionProp == "public"
val targetApplicationId = if (isPublicAdsEdition) "com.aurastream.publicapp" else "com.aurastream.app"

val googleServicesFile = file("google-services.json")
val hasMatchingGoogleServices = googleServicesFile.isFile && runCatching {
    val raw = googleServicesFile.readText()
    raw.contains("\"package_name\"") &&
        raw.contains("\"$targetApplicationId\"") &&
        raw.contains("\"project_id\"")
}.getOrDefault(false)

if (hasMatchingGoogleServices) {
    apply(plugin = "com.google.gms.google-services")
} else {
    logger.lifecycle(
        "AuraStream: app/google-services.json missing or lacks client for '$targetApplicationId'; " +
            "skipping Google Services plugin so APK builds cleanly without Firebase credentials."
    )
}

android {
    namespace = "com.aurastream.app"
    compileSdk = 36

    // AdMob IDs are wired exclusively into the Public Edition (com.aurastream.publicapp).
    // Personal Edition (com.aurastream.app) remains 100% Ad-Free with zero AdMob SDK or tracking.
    val admobAppId = if (isPublicAdsEdition) {
        ((project.findProperty("admobAppId") as? String)
            ?: System.getenv("ADMOB_APP_ID"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "ca-app-pub-5356761432305414~7696108176"
    } else {
        ""
    }
    val admobBannerUnitId = if (isPublicAdsEdition) {
        ((project.findProperty("admobBannerUnitId") as? String)
            ?: System.getenv("ADMOB_BANNER_UNIT_ID"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "ca-app-pub-5356761432305414/9804055909"
    } else {
        ""
    }
    val admobInterstitialUnitId = if (isPublicAdsEdition) {
        ((project.findProperty("admobInterstitialUnitId") as? String)
            ?: System.getenv("ADMOB_INTERSTITIAL_UNIT_ID"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "ca-app-pub-5356761432305414/9405821846"
    } else {
        ""
    }
    val admobNativeUnitId = if (isPublicAdsEdition) {
        ((project.findProperty("admobNativeUnitId") as? String)
            ?: System.getenv("ADMOB_NATIVE_UNIT_ID"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "ca-app-pub-5356761432305414/5760869116"
    } else {
        ""
    }

    // Adsterra placement configuration (Banner 32-hex key, Native 32-hex key, Smartlink URL, Placement ID, Script Host).
    // Override at build time with -PadsterraBannerKey=... -PadsterraSmartlinkUrl=... -PadsterraPlacementId=... or env vars.
    val adsterraBannerKey = ((project.findProperty("adsterraBannerKey") as? String)
        ?: System.getenv("ADSTERRA_BANNER_KEY"))
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "a31294850c38d8989496b84e96560174"
    val adsterraNativeKey = ((project.findProperty("adsterraNativeKey") as? String)
        ?: System.getenv("ADSTERRA_NATIVE_KEY"))
        ?.trim()
        .orEmpty()
    val adsterraSmartlinkUrl = ((project.findProperty("adsterraSmartlinkUrl") as? String)
        ?: System.getenv("ADSTERRA_SMARTLINK_URL"))
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "https://auctionr.org/4/a31294850c38d8989496b84e96560174"
    val adsterraPlacementId = ((project.findProperty("adsterraPlacementId") as? String)
        ?: System.getenv("ADSTERRA_PLACEMENT_ID"))
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "32648680"
    val adsterraScriptHost = ((project.findProperty("adsterraScriptHost") as? String)
        ?: System.getenv("ADSTERRA_SCRIPT_HOST"))
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "www.highperformanceformat.com"

    defaultConfig {
        applicationId = targetApplicationId
        minSdk = 24
        targetSdk = 36
        versionCode = 238
        versionName = "0.1.138"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        manifestPlaceholders["appLabel"] = if (isPublicAdsEdition) "AuraStream Public" else "AuraStream"
        manifestPlaceholders["admobAppId"] = admobAppId

        buildConfigField("boolean", "ADS_ENABLED", isPublicAdsEdition.toString())
        buildConfigField("String", "APP_EDITION", "\"$editionProp\"")
        buildConfigField(
            "String",
            "EDITION_DISPLAY_NAME",
            if (isPublicAdsEdition) "\"Public Edition\"" else "\"Personal Edition\""
        )
        buildConfigField("String", "ADMOB_APP_ID", "\"$admobAppId\"")
        buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$admobBannerUnitId\"")
        buildConfigField("String", "ADMOB_INTERSTITIAL_UNIT_ID", "\"$admobInterstitialUnitId\"")
        buildConfigField("String", "ADMOB_NATIVE_UNIT_ID", "\"$admobNativeUnitId\"")
        buildConfigField("String", "ADSTERRA_BANNER_KEY", "\"$adsterraBannerKey\"")
        buildConfigField("String", "ADSTERRA_NATIVE_KEY", "\"$adsterraNativeKey\"")
        buildConfigField("String", "ADSTERRA_SMARTLINK_URL", "\"$adsterraSmartlinkUrl\"")
        buildConfigField("String", "ADSTERRA_PLACEMENT_ID", "\"$adsterraPlacementId\"")
        buildConfigField("String", "ADSTERRA_SCRIPT_HOST", "\"$adsterraScriptHost\"")
    }

    signingConfigs {
        create("debugConfig") {
            val ks = file("${rootDir}/debug.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            val ks = file("${rootDir}/debug.keystore")
            if (ks.exists()) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val ks = file("${rootDir}/debug.keystore")
            if (ks.exists()) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add(if (isPublicAdsEdition) "src/publicads/java" else "src/personal/java")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    // Unused: custom ViewModel/state navigation is used instead of Navigation Compose
    // implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.okhttp)
    // Unused: covers use custom AES-decrypting AesImageDecryptor + DecryptingCoverImage
    // implementation(libs.coil.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.ui)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.ai)
    implementation(libs.firebase.appcheck.recaptcha)
    implementation(libs.firebase.appcheck.debug)
    // Removed 62.6 MB ML Kit native binaries; HybridDramaTranslator uses Firebase AI Gemini + built-in dictionary
    // implementation(libs.mlkit.translate)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    // Google Mobile Ads SDK is compiled ONLY into the Public Edition APK (com.aurastream.publicapp).
    // Personal Edition (com.aurastream.app) excludes play-services-ads completely.
    if (isPublicAdsEdition) {
        implementation(libs.play.services.ads)
    }

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

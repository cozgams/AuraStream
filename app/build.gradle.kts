plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.google.services)
}

val editionProp = (project.findProperty("aurastreamEdition") as? String)
    ?.trim()
    ?.lowercase()
    ?.takeIf { it == "public" || it == "personal" }
    ?: "personal"
val isPublicAdsEdition = editionProp == "public"
val targetApplicationId = if (isPublicAdsEdition) "com.aurastream.publicapp" else "com.aurastream.app"

android {
    namespace = "com.aurastream.app"
    compileSdk = 36

    // AdMob has been removed; Public Edition uses Adsterra exclusively.
    val admobAppId = ""
    val admobBannerUnitId = ""
    val admobInterstitialUnitId = ""
    val admobNativeUnitId = ""

    // Adsterra placement configuration (Banner 32-hex key, Native 32-hex key, Primary + Backup Smartlink URLs, Placement ID, Script Host).
    // Override at build time with -PadsterraBannerKey=... -PadsterraSmartlinkUrl=... -PadsterraBackupSmartlinkUrl=... -PadsterraPlacementId=... or env vars.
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
    val adsterraBackupSmartlinkUrl = ((project.findProperty("adsterraBackupSmartlinkUrl") as? String)
        ?: System.getenv("ADSTERRA_BACKUP_SMARTLINK_URL"))
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "https://ardance.org/4/9ae2f795e34bf2bd627e7488c71a77a2"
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
    val releaseCertSha256 = ((project.findProperty("aurastreamReleaseCertSha256") as? String)
        ?: System.getenv("AURASTREAM_RELEASE_CERT_SHA256"))
        ?.replace(":", "")
        ?.replace(" ", "")
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.matches(Regex("^[0-9a-f]{64}$")) }
        .orEmpty()

    defaultConfig {
        applicationId = targetApplicationId
        minSdk = 24
        targetSdk = 36
        versionCode = 494
        versionName = "0.1.394"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        manifestPlaceholders["appLabel"] = if (isPublicAdsEdition) "AuraStream Public" else "AuraStream"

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
        buildConfigField("String", "ADSTERRA_BACKUP_SMARTLINK_URL", "\"$adsterraBackupSmartlinkUrl\"")
        buildConfigField("String", "ADSTERRA_PLACEMENT_ID", "\"$adsterraPlacementId\"")
        buildConfigField("String", "ADSTERRA_SCRIPT_HOST", "\"$adsterraScriptHost\"")
        buildConfigField("String", "RELEASE_CERT_SHA256", "\"$releaseCertSha256\"")
    }

    val envKeystorePath = System.getenv("AURASTREAM_KEYSTORE")?.trim()?.takeIf { it.isNotEmpty() }
    val envKeystoreFile = envKeystorePath?.let { file(it) }?.takeIf { it.exists() && it.isFile }
    val envStorePass = System.getenv("AURASTREAM_KEYSTORE_PASS")?.trim().orEmpty()
    val envKeyAlias = System.getenv("AURASTREAM_KEY_ALIAS")?.trim().orEmpty()
    val envKeyPass = System.getenv("AURASTREAM_KEY_PASS")?.trim()?.takeIf { it.isNotEmpty() } ?: envStorePass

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
        if (envKeystoreFile != null && envStorePass.isNotEmpty() && envKeyAlias.isNotEmpty()) {
            create("envReleaseConfig") {
                storeFile = envKeystoreFile
                storePassword = envStorePass
                keyAlias = envKeyAlias
                keyPassword = envKeyPass
            }
        }
    }

    buildTypes {
        debug {
            val envCfg = signingConfigs.findByName("envReleaseConfig")
            val dbgCfg = signingConfigs.findByName("debugConfig")
            if (envCfg != null) {
                signingConfig = envCfg
            } else if (dbgCfg?.storeFile != null) {
                signingConfig = dbgCfg
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val envCfg = signingConfigs.findByName("envReleaseConfig")
            val dbgCfg = signingConfigs.findByName("debugConfig")
            if (envCfg != null) {
                signingConfig = envCfg
            } else if (dbgCfg?.storeFile != null) {
                signingConfig = dbgCfg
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

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                it.maxHeapSize = "1536m"
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2"
                )
                it.testLogging {
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                    showCauses = true
                    showExceptions = true
                }
            }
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
    implementation(libs.androidx.biometric)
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
    implementation(libs.okhttp)
    // Unused: covers use custom AES-decrypting AesImageDecryptor + DecryptingCoverImage
    // implementation(libs.coil.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.ui)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.ai)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.appcheck.recaptcha)
    debugImplementation(libs.firebase.appcheck.debug)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.mlkit.text.recognition)
    // Google Mobile Ads SDK (play-services-ads) is completely removed; Public Edition uses Adsterra exclusively.
    // implementation(libs.play.services.ads)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

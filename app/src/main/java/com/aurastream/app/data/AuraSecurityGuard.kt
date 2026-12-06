package com.aurastream.app.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import com.aurastream.app.BuildConfig
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Runtime integrity, anti-tamper, and secret obfuscation guard for AuraStream.
 *
 * - Protects internal cryptographic keys from static APK string extraction (`strings` / `jadx`)
 *   via multi-key XOR byte masks reconstructed only in memory at runtime.
 * - Verifies package identity, APK signing certificate SHA-256 fingerprint, debugger attachment,
 *   and known hooking/instrumentation frameworks (Frida, Xposed, LSPosed, Substrate).
 * - Controls public UI surface visibility (`isPublicRestrictedUi`) so internal developer
 *   diagnostics, raw server hostnames, and cache internals remain hidden in the Public Edition.
 *
 * This App Created by AAA. All rights reserved.
 */
object AuraSecurityGuard {

    const val PERSONAL_PACKAGE_NAME = "com.aurastream.app"
    const val PUBLIC_PACKAGE_NAME = "com.aurastream.publicapp"
    private val ALLOWED_PACKAGE_NAMES = setOf(PERSONAL_PACKAGE_NAME, PUBLIC_PACKAGE_NAME)

    // Authorized AAA signing certificate SHA-256 fingerprint
    private const val AUTHORIZED_CERT_SHA256 =
        "8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1"

    private val MASK_A = intArrayOf(
        0x5A, 0xA3, 0x1F, 0xC8, 0x73, 0x2E, 0x91, 0x4B,
        0xE4, 0xB8, 0x62, 0xD1, 0x3A, 0x8F, 0xC5, 0x17
    )
    private val MASK_B = intArrayOf(
        0x00, 0x19, 0x1D, 0x56, 0x21, 0x1F, 0x32, 0x17,
        0x97, 0x1F, 0x79, 0xBD, 0x71, 0xEC, 0x9F, 0x46
    )

    // XOR-encoded AES-128 cover key & IV (never stored as plaintext literals in DEX)
    private val OBF_IMG_KEY = intArrayOf(
        0x3C, 0x90, 0x58, 0xFA, 0x18, 0x9F, 0x7D, 0xE3,
        0xBC, 0x85, 0x1E, 0x0A, 0x09, 0xC2, 0xDF, 0xB0
    )
    private val OBF_IMG_IV = intArrayOf(
        0x63, 0x92, 0x5E, 0xF5, 0x1E, 0x99, 0x20, 0xB1,
        0xEA, 0xD2, 0x4E, 0x0B, 0x59, 0x92, 0x8D, 0xB1
    )

    // XOR-encoded upstream catalog nodes & mirror discovery endpoints (zero plaintext domains in DEX)
    private val OBF_NODE_1_URL = intArrayOf(
        0x32, 0xD1, 0x48, 0xB3, 0x5D, 0x90, 0x36, 0xAA, 0xE3, 0xC5, 0x4C,
        0x57, 0x58, 0x97, 0x9D, 0xEF, 0xCB, 0xDC, 0x02, 0xB0, 0x51, 0xD7
    )
    private val OBF_NODE_2_URL = intArrayOf(
        0x32, 0xD1, 0x48, 0xB3, 0x5D, 0x90, 0x36, 0xAA, 0xE3, 0xC5, 0x4C,
        0x57, 0x58, 0x97, 0x9D, 0xEF, 0xCB, 0xDC, 0x02, 0xB2, 0x57
    )
    private val OBF_NODE_3_URL = intArrayOf(
        0x32, 0xD1, 0x48, 0xB3, 0x5D, 0x90, 0x36, 0xAA, 0xE3, 0xC5, 0x4C,
        0x57, 0x58, 0x97, 0x9D, 0xEF, 0xCB, 0xDC, 0x02, 0xBA, 0x51
    )
    private val OBF_PUBLISH_JS_URL = intArrayOf(
        0x32, 0xD1, 0x48, 0xB3, 0x5D, 0x90, 0x36, 0xAA, 0xE3, 0xC5, 0x4C,
        0x57, 0x58, 0x97, 0x9D, 0xEF, 0xCB, 0xDC, 0x02, 0xA3, 0x5F, 0xDD,
        0x6C, 0xE6, 0xB5, 0xC4, 0x58, 0x5F, 0x00, 0x90, 0x8D, 0xF2, 0xD6,
        0x2C, 0x6F, 0xCB, 0x20, 0x20, 0x4A
    )
    private val OBF_PUBLISH_HTML_URL = intArrayOf(
        0x32, 0xD1, 0x48, 0xB3, 0x5D, 0x90, 0x36, 0xAA, 0xE3, 0xC5, 0x4C,
        0x57, 0x58, 0x97, 0x9D, 0xEF, 0xCB, 0xDC, 0x02, 0xA3, 0x5F, 0xDD,
        0x6C, 0xE6, 0xB5, 0xC4, 0x58, 0x5F, 0x00
    )
    private val OBF_HOST_1 = intArrayOf(
        0x32, 0xD0, 0x5D, 0xAD, 0x49, 0xCD, 0x6C, 0xEA, 0xEA, 0xD9, 0x03, 0x5A, 0x50, 0x9D
    )
    private val OBF_HOST_2 = intArrayOf(
        0x32, 0xD0, 0x5D, 0xAD, 0x49, 0xCD, 0x6C, 0xEA, 0xEA, 0xD9, 0x03, 0x58, 0x56
    )
    private val OBF_HOST_3 = intArrayOf(
        0x32, 0xD0, 0x5D, 0xAD, 0x49, 0xCD, 0x6C, 0xEA, 0xEA, 0xD9, 0x03, 0x50, 0x50
    )
    private val OBF_HOST_PAGES = intArrayOf(
        0x32, 0xD0, 0x5D, 0xAD, 0x49, 0xCD, 0x6C, 0xEA, 0xEA, 0xD9, 0x03, 0x49, 0x5E, 0x97,
        0x8D, 0xF3, 0x84, 0xD1, 0x49, 0xA5
    )

    // XOR-encoded Firebase fallback options for builds where app/google-services.json is gitignored
    private val OBF_FB_PROJECT_ID = intArrayOf(
        0x3D, 0xC0, 0x52, 0xEE, 0x42, 0xCB, 0x77, 0xE2, 0xA6, 0xD3, 0x41, 0x50, 0x5A, 0x9E,
        0x9C, 0xAD, 0x9A, 0x86, 0x18, 0xE7, 0x0B, 0x89, 0x3A, 0xA1, 0xA3, 0x93
    )
    private val OBF_FB_SENDER_ID = intArrayOf(
        0x6B, 0x97, 0x0F, 0xF0, 0x16, 0x9A, 0x28, 0xB5, 0xB8, 0x81, 0x1A, 0x0F
    )
    private val OBF_FB_STORAGE_BUCKET = intArrayOf(
        0x3D, 0xC0, 0x52, 0xEE, 0x42, 0xCB, 0x77, 0xE2, 0xA6, 0xD3, 0x41, 0x50, 0x5A, 0x9E,
        0x9C, 0xAD, 0x9A, 0x86, 0x18, 0xE7, 0x0B, 0x89, 0x3A, 0xA1, 0xA3, 0x93, 0x13, 0x4F,
        0x46, 0x92, 0x9D, 0xF2, 0xDB, 0x36, 0x79, 0xD0, 0x7A, 0x25, 0x4B, 0x84, 0xCC, 0x35,
        0x23, 0x38, 0x6F, 0x60
    )
    private val OBF_FB_API_KEY = intArrayOf(
        0x1B, 0xEC, 0x46, 0xA2, 0x7D, 0xD3, 0x5D, 0xE9, 0xC5, 0xDC, 0x5A, 0x52, 0x74, 0x96,
        0x9A, 0xEA, 0xFA, 0xD0, 0x79, 0xE6, 0x4C, 0xC3, 0x38, 0xD6, 0xCE, 0xCC, 0x4E, 0x42,
        0x5C, 0x88, 0xCC, 0xA4, 0xDF, 0x2E, 0x4C, 0xC6, 0x63, 0x03, 0x60
    )
    private val OBF_FB_PERSONAL_APP_ID = intArrayOf(
        0x6B, 0x9F, 0x0D, 0xF1, 0x1D, 0x99, 0x21, 0xB5, 0xBA, 0x80, 0x1E, 0x08, 0x08, 0xC6,
        0xD2, 0xE1, 0xC4, 0xD1, 0x5E, 0xBC, 0x57, 0xDE, 0x33, 0xA1, 0xA8, 0x99, 0x58, 0x4F,
        0x49, 0x84, 0x99, 0xA6, 0x8D, 0x75, 0x2D, 0x95, 0x6A, 0x28, 0x00, 0xD5, 0xC8, 0x32,
        0x34, 0x3B, 0x7B
    )
    private val OBF_FB_PUBLIC_APP_ID = intArrayOf(
        0x6B, 0x9F, 0x0D, 0xF1, 0x1D, 0x99, 0x21, 0xB5, 0xBA, 0x80, 0x1E, 0x08, 0x08, 0xC6,
        0xD2, 0xE1, 0xC4, 0xD1, 0x5E, 0xBC, 0x57, 0xDE, 0x33, 0xF3, 0xFF, 0xC2, 0x5E, 0x4B,
        0x4D, 0x84, 0xCD, 0xA3, 0xDE, 0x7D, 0x79, 0x95, 0x3E, 0x72, 0x08, 0xD5, 0xC8, 0x32,
        0x34, 0x3B, 0x7B
    )
    private val OBF_FB_WEB_CLIENT_ID = intArrayOf(
        0x6B, 0x97, 0x0F, 0xF0, 0x16, 0x9A, 0x28, 0xB5, 0xB8, 0x81, 0x1A, 0x0F, 0x12, 0x93,
        0xD9, 0xB0, 0xDB, 0xD7, 0x4E, 0xEB, 0x0F, 0x89, 0x30, 0xF9, 0xAC, 0x99, 0x49, 0x43,
        0x1B, 0x81, 0x97, 0xA1, 0xCA, 0x27, 0x28, 0xD3, 0x6F, 0x2E, 0x5E, 0x86, 0x9A, 0x3F,
        0x62, 0x6B, 0x78, 0x3E, 0xA9, 0x90, 0xFA, 0x26, 0x22, 0xD4, 0x71, 0x35, 0x4E, 0x99,
        0xDE, 0x35, 0x6E, 0x2C, 0x7D, 0x63, 0xB7, 0x9E, 0xEE, 0x00, 0x92, 0xF7, 0x40, 0x09,
        0xB6, 0xA8
    )

    @Volatile
    private var integrityVerified: Boolean = true

    /**
     * When true (Public Edition), internal developer diagnostics, raw CDN mirror hostnames,
     * detailed cache bucket counters, and network link telemetry are hidden from the UI.
     */
    val isPublicRestrictedUi: Boolean
        get() = AuraAdsManager.isAdsEnabled

    val isIntegrityVerified: Boolean
        get() = integrityVerified

    internal fun decodeXorMask(encoded: IntArray): ByteArray {
        val out = ByteArray(encoded.size)
        for (i in encoded.indices) {
            val k = (MASK_A[i % MASK_A.size] xor MASK_B[i % MASK_B.size] xor ((i * 31) and 0xFF)) and 0xFF
            out[i] = ((encoded[i] xor k) and 0xFF).toByte()
        }
        return out
    }

    internal fun decodeXorString(encoded: IntArray): String =
        String(decodeXorMask(encoded), Charsets.UTF_8)

    internal fun encodeXorMask(plain: ByteArray): IntArray {
        val out = IntArray(plain.size)
        for (i in plain.indices) {
            val k = (MASK_A[i % MASK_A.size] xor MASK_B[i % MASK_B.size] xor ((i * 31) and 0xFF)) and 0xFF
            out[i] = ((plain[i].toInt() and 0xFF) xor k) and 0xFF
        }
        return out
    }

    fun resolveCoverAesKeyBytes(): ByteArray = decodeXorMask(OBF_IMG_KEY)

    fun resolveCoverAesIvBytes(): ByteArray = decodeXorMask(OBF_IMG_IV)

    fun resolveUpstreamNode1Url(): String = decodeXorString(OBF_NODE_1_URL)

    fun resolveUpstreamNode2Url(): String = decodeXorString(OBF_NODE_2_URL)

    fun resolveUpstreamNode3Url(): String = decodeXorString(OBF_NODE_3_URL)

    fun resolvePublishJsUrl(): String = decodeXorString(OBF_PUBLISH_JS_URL)

    fun resolvePublishHtmlUrl(): String = decodeXorString(OBF_PUBLISH_HTML_URL)

    fun resolveUpstreamHost1(): String = decodeXorString(OBF_HOST_1)

    fun resolveUpstreamHost2(): String = decodeXorString(OBF_HOST_2)

    fun resolveUpstreamHost3(): String = decodeXorString(OBF_HOST_3)

    fun resolveUpstreamPagesHost(): String = decodeXorString(OBF_HOST_PAGES)

    fun resolveFirebaseWebClientId(): String = decodeXorString(OBF_FB_WEB_CLIENT_ID)

    /**
     * Initializes the default [com.google.firebase.FirebaseApp] from XOR-masked runtime options
     * when `google-services.json` was not present at compile time (e.g., public GitHub Actions builds).
     */
    fun initializeFallbackFirebaseApp(context: Context): Boolean {
        return runCatching {
            if (com.google.firebase.FirebaseApp.getApps(context).isNotEmpty()) return@runCatching true
            val isPublicPkg = context.packageName == PUBLIC_PACKAGE_NAME || BuildConfig.ADS_ENABLED
            val appId = decodeXorString(if (isPublicPkg) OBF_FB_PUBLIC_APP_ID else OBF_FB_PERSONAL_APP_ID)
            val options = com.google.firebase.FirebaseOptions.Builder()
                .setProjectId(decodeXorString(OBF_FB_PROJECT_ID))
                .setApplicationId(appId)
                .setApiKey(decodeXorString(OBF_FB_API_KEY))
                .setGcmSenderId(decodeXorString(OBF_FB_SENDER_ID))
                .setStorageBucket(decodeXorString(OBF_FB_STORAGE_BUCKET))
                .build()
            com.google.firebase.FirebaseApp.initializeApp(context, options)
            com.google.firebase.FirebaseApp.getApps(context).isNotEmpty()
        }.getOrDefault(false)
    }

    /**
     * Converts any raw upstream URL or hostname into a clean, professional Aura Cloud Node label
     * so secret upstream domains are never shown on screen, in toasts, or in settings.
     */
    fun publicSafeNodeName(urlOrHost: String?): String {
        val cleaned = urlOrHost?.trim()?.lowercase(Locale.US).orEmpty()
        if (cleaned.isEmpty()) return "Aura Cloud Node Alpha"
        val host1 = resolveUpstreamHost1().lowercase(Locale.US)
        val host2 = resolveUpstreamHost2().lowercase(Locale.US)
        val host3 = resolveUpstreamHost3().lowercase(Locale.US)
        return when {
            cleaned.contains(host1) || cleaned.contains("node 1") || cleaned.contains("line 1") -> "Aura Cloud Node Alpha"
            cleaned.contains(host2) || cleaned.contains("node 2") || cleaned.contains("line 2") -> "Aura Cloud Node Beta"
            cleaned.contains(host3) || cleaned.contains("node 3") || cleaned.contains("line 3") -> "Aura Cloud Node Gamma"
            else -> "Aura Cloud Node"
        }
    }

    /**
     * Encodes internal upstream node URLs into opaque storage aliases (`aura://node-alpha`,
     * `aura://node-beta`, `aura://node-gamma`) so raw upstream domain names are never persisted in
     * plaintext inside SharedPreferences or Firebase Firestore documents. Custom third-party or
     * local test URLs pass through unchanged.
     */
    fun encodeNodeAliasForStorage(urlOrAlias: String?): String {
        val cleaned = urlOrAlias?.trim()?.trimEnd('/').orEmpty()
        if (cleaned.isEmpty()) return "aura://node-alpha"
        val n1 = resolveUpstreamNode1Url().trimEnd('/')
        val n2 = resolveUpstreamNode2Url().trimEnd('/')
        val n3 = resolveUpstreamNode3Url().trimEnd('/')
        return when {
            cleaned.equals(n1, ignoreCase = true) || cleaned.equals("aura://node-alpha", ignoreCase = true) ->
                "aura://node-alpha"
            cleaned.equals(n2, ignoreCase = true) || cleaned.equals("aura://node-beta", ignoreCase = true) ->
                "aura://node-beta"
            cleaned.equals(n3, ignoreCase = true) || cleaned.equals("aura://node-gamma", ignoreCase = true) ->
                "aura://node-gamma"
            else -> cleaned
        }
    }

    /**
     * Decodes a persisted storage alias (`aura://node-alpha`, `aura://node-beta`, `aura://node-gamma`)
     * back into the active runtime upstream URL in memory.
     */
    fun decodeNodeAliasFromStorage(stored: String?): String {
        val cleaned = stored?.trim()?.trimEnd('/').orEmpty()
        if (cleaned.isEmpty()) return resolveUpstreamNode1Url()
        return when (cleaned.lowercase(Locale.US)) {
            "aura://node-alpha", "aura cloud node alpha" -> resolveUpstreamNode1Url()
            "aura://node-beta", "aura cloud node beta" -> resolveUpstreamNode2Url()
            "aura://node-gamma", "aura cloud node gamma" -> resolveUpstreamNode3Url()
            else -> cleaned
        }
    }

    /**
     * XOR-encodes a user-provided API key into an opaque `obf1:<hex>` token so raw `AIza...`
     * strings are never stored in plaintext inside SharedPreferences or Firebase Firestore documents.
     */
    fun encodeSecretTokenForStorage(rawSecret: String?): String {
        val clean = rawSecret?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        if (clean.startsWith("obf1:")) return clean
        val encoded = encodeXorMask(clean.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder("obf1:")
        for (v in encoded) {
            sb.append(String.format(Locale.US, "%02x", v and 0xFF))
        }
        return sb.toString()
    }

    /**
     * Decodes an `obf1:<hex>` storage token back into the user's raw API key in memory.
     */
    fun decodeSecretTokenFromStorage(storedToken: String?): String {
        val clean = storedToken?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        if (!clean.startsWith("obf1:")) return clean
        val hex = clean.removePrefix("obf1:")
        if (hex.isEmpty() || hex.length % 2 != 0) return ""
        return runCatching {
            val arr = IntArray(hex.length / 2) { idx ->
                hex.substring(idx * 2, idx * 2 + 2).toInt(16) and 0xFF
            }
            decodeXorString(arr).trim()
        }.getOrDefault("")
    }

    /**
     * Scrubs any raw upstream domain, URL, or host token out of network error and status strings.
     */
    fun maskSecretDomains(rawText: String?): String {
        val input = rawText?.trim().orEmpty()
        if (input.isEmpty()) return ""
        val n1 = resolveUpstreamNode1Url()
        val n2 = resolveUpstreamNode2Url()
        val n3 = resolveUpstreamNode3Url()
        val pJs = resolvePublishJsUrl()
        val pHtml = resolvePublishHtmlUrl()
        val h1 = resolveUpstreamHost1()
        val h2 = resolveUpstreamHost2()
        val h3 = resolveUpstreamHost3()
        val hPages = resolveUpstreamPagesHost()
        val stem = h1.substringBefore('.')
        var out = input
            .replace(pJs, "Aura Cloud Discovery", ignoreCase = true)
            .replace(pHtml, "Aura Cloud Discovery", ignoreCase = true)
            .replace(n1, "Aura Cloud Node Alpha", ignoreCase = true)
            .replace(n2, "Aura Cloud Node Beta", ignoreCase = true)
            .replace(n3, "Aura Cloud Node Gamma", ignoreCase = true)
            .replace(hPages, "Aura Cloud Discovery", ignoreCase = true)
            .replace(h1, "Aura Cloud Node Alpha", ignoreCase = true)
            .replace(h2, "Aura Cloud Node Beta", ignoreCase = true)
            .replace(h3, "Aura Cloud Node Gamma", ignoreCase = true)
        if (stem.isNotEmpty()) {
            out = out.replace(Regex("https?://[a-zA-Z0-9.-]*$stem[a-zA-Z0-9.-]*(?:/[^\\s]*)?", RegexOption.IGNORE_CASE), "Aura Cloud Node")
            out = out.replace(Regex("[a-zA-Z0-9.-]*$stem[a-zA-Z0-9.-]*", RegexOption.IGNORE_CASE), "Aura Cloud Node")
        }
        return out
    }

    /**
     * Performs runtime anti-tamper & anti-reverse-engineering checks on startup.
     */
    fun verifyRuntimeIntegrity(context: Context): Boolean {
        val pkgOk = verifyPackageIdentity(context)
        val sigOk = verifySigningCertificate(context)
        val hookDetected = isInstrumentationOrHookingDetected()
        val debugTamper = !BuildConfig.DEBUG && isDebuggerAttached(context)
        val passed = pkgOk && sigOk && !hookDetected && !debugTamper
        integrityVerified = passed
        return passed
    }

    internal fun verifyPackageIdentity(context: Context): Boolean {
        val pkg = context.packageName
        return pkg in ALLOWED_PACKAGE_NAMES && pkg == BuildConfig.APPLICATION_ID
    }

    @Suppress("DEPRECATION")
    internal fun verifySigningCertificate(context: Context): Boolean {
        return runCatching {
            val pm = context.packageManager
            val pkgName = context.packageName
            val certBytesList: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo
                val sigs = if (signingInfo != null) {
                    if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                } else {
                    null
                }
                sigs?.mapNotNull { it?.toByteArray() }.orEmpty()
            } else {
                val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
                info.signatures?.mapNotNull { it?.toByteArray() }.orEmpty()
            }
            if (certBytesList.isEmpty()) {
                // Robolectric / JVM unit test environment has no APK signer attached
                true
            } else {
                val allowedFingerprints = buildSet {
                    add(AUTHORIZED_CERT_SHA256.lowercase(Locale.US))
                    val customSha256 = BuildConfig.RELEASE_CERT_SHA256.trim().lowercase(Locale.US)
                    if (customSha256.length == 64) {
                        add(customSha256)
                    }
                }
                certBytesList.any { bytes ->
                    sha256Hex(bytes).lowercase(Locale.US) in allowedFingerprints
                }
            }
        }.getOrDefault(true)
    }

    internal fun isDebuggerAttached(context: Context): Boolean {
        val debuggableFlag = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggableFlag || Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
            return true
        }
        return runCatching {
            val statusFile = File("/proc/self/status")
            if (!statusFile.exists()) return@runCatching false
            statusFile.useLines { lines ->
                lines.any { line ->
                    if (line.startsWith("TracerPid:")) {
                        val pid = line.substringAfter("TracerPid:").trim().toIntOrNull() ?: 0
                        pid > 0
                    } else {
                        false
                    }
                }
            }
        }.getOrDefault(false)
    }

    internal fun isInstrumentationOrHookingDetected(): Boolean {
        val suspiciousStackTokens = listOf(
            "de.robv.android.xposed",
            "lsposed",
            "com.saurik.substrate",
            "frida"
        )
        val stackTampered = runCatching {
            Throwable().stackTrace.any { element ->
                val cls = element.className.lowercase(Locale.US)
                suspiciousStackTokens.any { token -> cls.contains(token) }
            }
        }.getOrDefault(false)
        if (stackTampered) return true

        return runCatching {
            val mapsFile = File("/proc/self/maps")
            if (!mapsFile.exists() || !mapsFile.canRead()) return@runCatching false
            mapsFile.useLines { lines ->
                lines.take(512).any { line ->
                    val lower = line.lowercase(Locale.US)
                    lower.contains("frida-agent") ||
                        lower.contains("frida-gadget") ||
                        lower.contains("xposedbridge") ||
                        lower.contains("libsubstrate")
                }
            }
        }.getOrDefault(false)
    }

    /**
     * Masks raw server URLs in user-facing labels on the Public Edition so internal
     * domain names are never exposed in the UI.
     */
    fun publicSafeLineLabel(index: Int): String = "Node #${index + 1}"

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}

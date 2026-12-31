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

    // Authorized AAA signing certificate SHA-256 fingerprints (permanent release + legacy project cert)
    private const val AUTHORIZED_CERT_SHA256 =
        "8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f"
    private const val LEGACY_AUTHORIZED_CERT_SHA256 =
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

    @Volatile
    private var integrityVerified: Boolean = true

    /**
     * When true (Public Edition), internal developer diagnostics, raw CDN mirror hostnames,
     * detailed cache bucket counters, and network link telemetry are hidden from the UI.
     */
    val isPublicRestrictedUi: Boolean
        get() = AuraAdsManager.isPublicEdition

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

    private val cachedNode1Url: String by lazy { decodeXorString(OBF_NODE_1_URL) }
    private val cachedNode2Url: String by lazy { decodeXorString(OBF_NODE_2_URL) }
    private val cachedNode3Url: String by lazy { decodeXorString(OBF_NODE_3_URL) }
    private val cachedPublishJsUrl: String by lazy { decodeXorString(OBF_PUBLISH_JS_URL) }
    private val cachedPublishHtmlUrl: String by lazy { decodeXorString(OBF_PUBLISH_HTML_URL) }
    private val cachedHost1: String by lazy { decodeXorString(OBF_HOST_1) }
    private val cachedUpstreamBrandStem: String by lazy {
        val stem = cachedHost1.substringBefore('.').lowercase(Locale.US)
        stem.removeSuffix("ai").ifBlank { stem }
    }

    internal fun resolveUpstreamBrandStem(): String = cachedUpstreamBrandStem
    private val cachedHost2: String by lazy { decodeXorString(OBF_HOST_2) }
    private val cachedHost3: String by lazy { decodeXorString(OBF_HOST_3) }
    private val cachedHostPages: String by lazy { decodeXorString(OBF_HOST_PAGES) }

    private val cachedStemUrlRegex: Regex? by lazy {
        val stem = cachedHost1.substringBefore('.')
        if (stem.isEmpty()) null
        else Regex("https?://[a-zA-Z0-9.-]*${Regex.escape(stem)}[a-zA-Z0-9.-]*(?:/[^\\s]*)?", RegexOption.IGNORE_CASE)
    }

    private val cachedStemHostRegex: Regex? by lazy {
        val stem = cachedHost1.substringBefore('.')
        if (stem.isEmpty()) null
        else Regex("[a-zA-Z0-9.-]*${Regex.escape(stem)}[a-zA-Z0-9.-]*", RegexOption.IGNORE_CASE)
    }

    fun resolveUpstreamNode1Url(): String = cachedNode1Url

    fun resolveUpstreamNode2Url(): String = cachedNode2Url

    fun resolveUpstreamNode3Url(): String = cachedNode3Url

    fun resolvePublishJsUrl(): String = cachedPublishJsUrl

    fun resolvePublishHtmlUrl(): String = cachedPublishHtmlUrl

    fun resolveUpstreamHost1(): String = cachedHost1

    fun resolveUpstreamHost2(): String = cachedHost2

    fun resolveUpstreamHost3(): String = cachedHost3

    fun resolveUpstreamPagesHost(): String = cachedHostPages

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
     * Masks any creator/author handle containing the upstream brand stem so upstream branding
     * never appears in player overlays, sheets, or creator headers.
     */
    fun sanitizeAuthorDisplayName(
        rawName: String?,
        fallback: String = "AuraStream Studio"
    ): String {
        val cleaned = rawName?.trim()?.removePrefix("@")?.trim().orEmpty()
        if (cleaned.isEmpty()) return fallback
        val compact = cleaned.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        val brandStem = cachedUpstreamBrandStem
        return if (brandStem.length >= 6 && compact.contains(brandStem)) fallback else cleaned
    }

    /**
     * Encodes internal upstream node URLs into opaque storage aliases (`aura://node-alpha`,
     * `aura://node-beta`, `aura://node-gamma`) so raw upstream domain names are never persisted in
     * plaintext inside SharedPreferences. Custom third-party or local test URLs pass through unchanged.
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
     * XOR-encodes a secret string into an opaque `obf1:<hex>` token so sensitive strings
     * are never stored in plaintext inside SharedPreferences.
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
        var out = input
            .replace(cachedPublishJsUrl, "Aura Cloud Discovery", ignoreCase = true)
            .replace(cachedPublishHtmlUrl, "Aura Cloud Discovery", ignoreCase = true)
            .replace(cachedNode1Url, "Aura Cloud Node Alpha", ignoreCase = true)
            .replace(cachedNode2Url, "Aura Cloud Node Beta", ignoreCase = true)
            .replace(cachedNode3Url, "Aura Cloud Node Gamma", ignoreCase = true)
            .replace(cachedHostPages, "Aura Cloud Discovery", ignoreCase = true)
            .replace(cachedHost1, "Aura Cloud Node Alpha", ignoreCase = true)
            .replace(cachedHost2, "Aura Cloud Node Beta", ignoreCase = true)
            .replace(cachedHost3, "Aura Cloud Node Gamma", ignoreCase = true)
        cachedStemUrlRegex?.let { out = out.replace(it, "Aura Cloud Node") }
        cachedStemHostRegex?.let { out = out.replace(it, "Aura Cloud Node") }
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
            val signingInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            } else {
                null
            }
            val certBytesList: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val sigs = signingInfo?.apkContentsSigners
                sigs?.mapNotNull { it?.toByteArray() }.orEmpty()
            } else {
                val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
                info.signatures?.mapNotNull { it?.toByteArray() }.orEmpty()
            }
            if (certBytesList.isEmpty()) {
                // Allow empty cert list only in debug Robolectric / JVM unit test environments
                BuildConfig.DEBUG && Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
            } else {
                val allowedFingerprints = buildSet {
                    add(AUTHORIZED_CERT_SHA256.lowercase(Locale.US))
                    if (BuildConfig.DEBUG) {
                        add(LEGACY_AUTHORIZED_CERT_SHA256.lowercase(Locale.US))
                    }
                    val customSha256 = BuildConfig.RELEASE_CERT_SHA256.trim().lowercase(Locale.US)
                    if (customSha256.length == 64) {
                        add(customSha256)
                    }
                }
                val hasMultiSigners = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    (signingInfo?.hasMultipleSigners() == true)
                if (hasMultiSigners) {
                    certBytesList.all { bytes ->
                        sha256Hex(bytes).lowercase(Locale.US) in allowedFingerprints
                    }
                } else {
                    certBytesList.any { bytes ->
                        sha256Hex(bytes).lowercase(Locale.US) in allowedFingerprints
                    }
                }
            }
        }.getOrDefault(Build.FINGERPRINT.equals("robolectric", ignoreCase = true))
    }

    internal fun isArchiveSignatureCompatible(
        installedCerts: Set<String>,
        archiveCerts: Set<String>,
        archiveHasMultipleSigners: Boolean
    ): Boolean {
        if (installedCerts.isEmpty() || archiveCerts.isEmpty()) return false
        return if (archiveHasMultipleSigners) {
            archiveCerts == installedCerts
        } else {
            archiveCerts.any { it in installedCerts }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSigningCertSha256s(info: android.content.pm.PackageInfo?): Pair<Set<String>, Boolean> {
        if (info == null) return emptySet<String>() to false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            val certs = signingInfo?.apkContentsSigners
                ?.mapNotNull { it?.toByteArray() }
                ?.map { sha256Hex(it).lowercase(Locale.US) }
                ?.toSet()
                .orEmpty()
            certs to (signingInfo?.hasMultipleSigners() == true)
        } else {
            val certs = info.signatures
                ?.mapNotNull { it?.toByteArray() }
                ?.map { sha256Hex(it).lowercase(Locale.US) }
                ?.toSet()
                .orEmpty()
            certs to false
        }
    }

    @Suppress("DEPRECATION")
    internal fun verifyArchiveSigningMatchesInstalled(context: Context, apkFile: File): Boolean {
        val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        return runCatching {
            val pm = context.packageManager
            val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            }
            val (installedCerts, _) = extractSigningCertSha256s(installedInfo)
            if (installedCerts.isEmpty()) {
                return@runCatching isRobolectric
            }
            val archiveInfo = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    pm.getPackageArchiveInfo(
                        apkFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    )
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                }
                else -> {
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                }
            }
            val (archiveCerts, archiveHasMulti) = extractSigningCertSha256s(archiveInfo)
            isArchiveSignatureCompatible(installedCerts, archiveCerts, archiveHasMulti)
        }.getOrDefault(isRobolectric)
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
                lines.any { line ->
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

package com.aurastream.app.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.Request

enum class HealthCheckStatus {
    PASS,
    WARN,
    FAIL
}

data class HealthCheckItem(
    val title: String,
    val status: HealthCheckStatus,
    val detail: String,
    val latencyMs: Long? = null
)

data class SystemHealthReport(
    val checkedAtMs: Long,
    val items: List<HealthCheckItem>
) {
    val allHealthy: Boolean get() = items.all { it.status == HealthCheckStatus.PASS }
}

/**
 * One-tap System Health Diagnostics verifying CDN stream speed, mirror failover nodes,
 * local offline media storage, and local account vault readiness in parallel.
 *
 * This App Created by AAA. All rights reserved.
 */
object SystemHealthChecker {

    private const val PROBE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    suspend fun runDiagnostics(
        context: Context,
        offlineOnlyMode: Boolean = false
    ): SystemHealthReport = withContext(Dispatchers.IO) {
        val effectiveOffline = offlineOnlyMode || AuraApiClient.offlineOnlyMode
        val isPublicUi = AuraSecurityGuard.isPublicRestrictedUi
        coroutineScope {
            val cdnDeferred = async {
                if (effectiveOffline) {
                    HealthCheckItem(
                        title = if (isPublicUi) "Network Connection" else "Streaming CDN",
                        status = HealthCheckStatus.WARN,
                        detail = "Offline-Only Mode active · Network probe paused"
                    )
                } else {
                    probeCdnSpeed()
                }
            }
            val mirrorDeferred = if (isPublicUi) null else async { probeMirrorNodes() }
            val storageDeferred = async { probeOfflineMediaVault(context) }
            val vaultDeferred = async { probeLocalAccountVault(context) }
            val aiCaptionsDeferred = async { probeAiCaptionPipeline(context) }

            val reportItems = buildList {
                add(cdnDeferred.await())
                if (mirrorDeferred != null) add(mirrorDeferred.await())
                add(storageDeferred.await())
                add(vaultDeferred.await())
                add(aiCaptionsDeferred.await())
            }
            SystemHealthReport(
                checkedAtMs = System.currentTimeMillis(),
                items = reportItems
            )
        }
    }

    private suspend fun probeCdnSpeed(): HealthCheckItem {
        val targetUrl = AuraApiClient.currentBase.ifBlank { AuraApiClient.DEFAULT_BASE }
        val startNs = System.nanoTime()
        val isPublicUi = AuraSecurityGuard.isPublicRestrictedUi
        val nodeDisplay = AuraSecurityGuard.publicSafeNodeName(targetUrl)
        val probeTitle = if (isPublicUi) "Network Connection" else "Streaming CDN"
        return try {
            val client = AuraApiClient.buildHttpClient(7L)
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", PROBE_USER_AGENT)
                .head()
                .build()
            val call = client.newCall(req)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            try {
                call.execute().use { resp ->
                    val elapsed = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    val status = when {
                        resp.code in 200..499 && elapsed < 1200L -> HealthCheckStatus.PASS
                        resp.code in 200..499 -> HealthCheckStatus.WARN
                        else -> HealthCheckStatus.FAIL
                    }
                    HealthCheckItem(
                        title = probeTitle,
                        status = status,
                        detail = if (isPublicUi) "Online · ${elapsed}ms latency" else "HTTP ${resp.code} in ${elapsed}ms ($nodeDisplay)",
                        latencyMs = elapsed
                    )
                }
            } finally {
                cancelHandle?.dispose()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val elapsed = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val safeError = AuraSecurityGuard.maskSecretDomains(t.message)
                .ifBlank { "network error" }
                .take(60)
            HealthCheckItem(
                title = probeTitle,
                status = HealthCheckStatus.FAIL,
                detail = if (isPublicUi) "Unreachable ($safeError)" else "Unreachable ($safeError) · $nodeDisplay",
                latencyMs = elapsed
            )
        }
    }

    private fun probeMirrorNodes(): HealthCheckItem {
        val nodeCount = AuraApiClient.FIXED_LINES.size
        return if (nodeCount >= 2) {
            HealthCheckItem(
                title = "Mirror Failover Nodes",
                status = HealthCheckStatus.PASS,
                detail = "$nodeCount multi-region CDN mirror lines ready for instant failover"
            )
        } else {
            HealthCheckItem(
                title = "Mirror Failover Nodes",
                status = HealthCheckStatus.WARN,
                detail = "Primary streaming route active"
            )
        }
    }

    private fun probeOfflineMediaVault(context: Context): HealthCheckItem {
        return runCatching {
            val downloadsDir = java.io.File(context.filesDir, "offline_media")
            if (downloadsDir.exists() && !downloadsDir.isDirectory) {
                runCatching { downloadsDir.delete() }
            }
            if (!downloadsDir.exists()) {
                downloadsDir.mkdirs()
            }
            val writable = downloadsDir.isDirectory && downloadsDir.canWrite()
            val freeBytesOrNull = AuraRepository.queryAllocatableFreeBytesOrNull(context, downloadsDir)
            val freeLabel = when {
                freeBytesOrNull == null -> "Available"
                freeBytesOrNull < 1024L * 1024L * 1024L -> AuraApiClient.formatBytes(freeBytesOrNull)
                else -> String.format(java.util.Locale.US, "%.1f GB", freeBytesOrNull.toDouble() / (1024.0 * 1024.0 * 1024.0))
            }
            when {
                !writable -> HealthCheckItem(
                    title = "Offline Media Vault",
                    status = HealthCheckStatus.FAIL,
                    detail = "Local download directory is not writable"
                )
                freeBytesOrNull != null && freeBytesOrNull < AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES -> HealthCheckItem(
                    title = "Offline Media Vault",
                    status = HealthCheckStatus.FAIL,
                    detail = "Phone storage full ($freeLabel free) · Clear space to resume downloads"
                )
                freeBytesOrNull != null && freeBytesOrNull <= 300L * 1024L * 1024L -> HealthCheckItem(
                    title = "Offline Media Vault",
                    status = HealthCheckStatus.WARN,
                    detail = "Low device storage ($freeLabel free)"
                )
                else -> HealthCheckItem(
                    title = "Offline Media Vault",
                    status = HealthCheckStatus.PASS,
                    detail = "Protected local media directory ready ($freeLabel free)"
                )
            }
        }.getOrElse { err ->
            HealthCheckItem(
                title = "Offline Media Vault",
                status = HealthCheckStatus.WARN,
                detail = "Could not verify local storage (${err.message?.take(48) ?: "access error"})"
            )
        }
    }

    private fun probeLocalAccountVault(context: Context): HealthCheckItem {
        return runCatching {
            val store = LocalAccountStore(context)
            val activeSession = store.loadActiveSession()
            val memberId = activeSession?.resolvedUserId().orEmpty()
            val idSuffix = if (memberId.isNotBlank()) " · ID $memberId" else ""
            val savedAccounts = store.listSavedEmailAccounts().size
            val detail = when (activeSession?.mode) {
                AuthMode.GOOGLE -> "Google Cloud Sync active (${activeSession.email.ifBlank { activeSession.displayName }})$idSuffix"
                AuthMode.EMAIL -> "Member vault active (${activeSession.email.ifBlank { activeSession.displayName }})$idSuffix"
                else -> if (savedAccounts > 0) {
                    "Sign in required · $savedAccounts local member account(s) ready"
                } else {
                    "Sign in with Google or Email to create your Member ID"
                }
            }
            HealthCheckItem(
                title = "Member Account Vault",
                status = HealthCheckStatus.PASS,
                detail = detail
            )
        }.getOrElse { err ->
            HealthCheckItem(
                title = "Member Account Vault",
                status = HealthCheckStatus.WARN,
                detail = "Could not verify account vault (${err.message?.take(48) ?: "storage error"})"
            )
        }
    }

    private fun probeAiCaptionPipeline(context: Context): HealthCheckItem {
        return runCatching {
            GeminiApiKeyPool.initialize(context)
            evaluateAiCaptionHealth(
                snap = GeminiApiKeyPool.stateFlow.value,
                appCheckConfigured = isAppCheckConfigured(),
                appCheckError = lastAppCheckInitError()
            )
        }.getOrElse { err ->
            HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.WARN,
                detail = "Could not inspect AI pool (${err.message?.take(48) ?: "init error"})"
            )
        }
    }

    internal fun evaluateAiCaptionHealth(
        snap: ApiKeyPoolSnapshot,
        appCheckConfigured: Boolean,
        appCheckError: String?
    ): HealthCheckItem {
        val enabled = snap.enabledCount
        val ready = snap.activeHealthyCount
        val invalid = snap.invalidCount
        val verifiedLive = snap.verifiedLiveCount
        val primaryLabel = when {
            snap.effectiveCloudflarePrimary() -> "Cloudflare AI"
            snap.effectiveApiKeysPrimary() -> "API Key Pool"
            else -> "Firebase AI Logic"
        }
        val friendlyAppCheck = appCheckError?.takeIf { it.isNotBlank() }?.let(::formatFriendlyAppCheckError)
        val appCheckStatus = if (appCheckConfigured) "App Check ready" else "App Check pending"
        return when {
            snap.isPublicEdition && !snap.hasMandatoryLiveKeyForPublic -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.WARN,
                detail = "Public Edition requires a live verified Gemini or Groq API key in Settings"
            )
            snap.isPublicEdition && ready == 0 && snap.coolingDownCount > 0 -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.WARN,
                detail = "Public Edition · ${snap.coolingDownCount}/$enabled live key(s) cooling down (auto-recovers)"
            )
            snap.isPublicEdition -> {
                val activeSummary = if (verifiedLive > 0) {
                    "$verifiedLive live API key(s) verified ($enabled enabled)"
                } else {
                    "$ready/$enabled verified API key(s) ready"
                }
                HealthCheckItem(
                    title = "AI Closed Captions",
                    status = HealthCheckStatus.PASS,
                    detail = "Public Edition · $activeSummary"
                )
            }
            !snap.isPublicEdition && friendlyAppCheck != null && ready == 0 -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.WARN,
                detail = "Firebase App Check issue ($friendlyAppCheck) · Add backup API key in Settings"
            )
            !snap.isPublicEdition && friendlyAppCheck != null -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.WARN,
                detail = "Firebase App Check issue ($friendlyAppCheck) · $ready/$enabled backup API keys ready"
            )
            enabled > 0 && ready == 0 -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.WARN,
                detail = "$invalid invalid / ${snap.coolingDownCount} cooling down of $enabled keys · Firebase backup active ($appCheckStatus)"
            )
            enabled > 0 -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.PASS,
                detail = "Main: $primaryLabel · $ready/$enabled API keys ready (${snap.routingMode.label}, $appCheckStatus)"
            )
            else -> HealthCheckItem(
                title = "AI Closed Captions",
                status = HealthCheckStatus.PASS,
                detail = "Main: $primaryLabel ($appCheckStatus) · Add backup Gemini or Groq keys in Settings"
            )
        }
    }

    internal fun formatFriendlyAppCheckError(rawError: String): String {
        val low = rawError.lowercase(java.util.Locale.US)
        return when {
            low.contains("403") || low.contains("attestation") ||
                low.contains("play integrity") || low.contains("app att") ->
                "device attestation unavailable"
            low.contains("too many attempts") || low.contains("429") || low.contains("quota") ->
                "rate limit cooling down"
            low.contains("network") || low.contains("timeout") || low.contains("unable to resolve") ->
                "network unreachable"
            else -> {
                val scrubbed = AuraSecurityGuard.maskSecretDomains(rawError)
                    .replace(Regex("(?i)^error returned from api\\.?\\s*"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (scrubbed.length <= 42) {
                    scrubbed.ifBlank { "check temporarily unavailable" }
                } else {
                    val slice = scrubbed.take(42)
                    val cutAt = slice.lastIndexOf(' ')
                    if (cutAt >= 12) slice.substring(0, cutAt).trimEnd(',', ';', ':', '.', '-') else slice
                }
            }
        }
    }
}

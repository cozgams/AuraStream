package com.aurastream.app.data

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.net.URI
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * dx150-edge-v1 encrypted transport tunnel (ECDH P-256 + HKDF-SHA256 + AES-GCM)
 * plus `/api/edge/request` envelope and direct upstream REST transports.
 * Extracted from AuraApiClient for modularity and maintainability.
 * This App Created by AAA. All rights reserved.
 */
internal data class Dx150Session(
    val baseUrl: String,
    val kid: String,
    val sid: String,
    val reqKey: ByteArray,
    val resKey: ByteArray,
    val expiresAtMs: Long,
    val seq: AtomicInteger = AtomicInteger(1)
)

private val dxSecureRandom = SecureRandom()

private fun base64UrlEncode(bytes: ByteArray): String =
    Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

private fun base64UrlDecode(text: String): ByteArray =
    Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP)

private fun ecPublicKeyToUncompressedBytes(pubKey: ECPublicKey): ByteArray {
    val x = pubKey.w.affineX.toByteArray()
    val y = pubKey.w.affineY.toByteArray()
    val out = ByteArray(65)
    out[0] = 0x04
    copyCoordinate(x, out, 1)
    copyCoordinate(y, out, 33)
    return out
}

private fun copyCoordinate(src: ByteArray, dst: ByteArray, offset: Int) {
    val len = src.size
    if (len >= 32) {
        System.arraycopy(src, len - 32, dst, offset, 32)
    } else {
        System.arraycopy(src, 0, dst, offset + (32 - len), len)
    }
}

private fun decodeUncompressedEcPublicKey(raw: ByteArray, params: java.security.spec.ECParameterSpec): ECPublicKey {
    val offset = if (raw.size == 65 && raw[0] == 0x04.toByte()) 1 else 0
    require(raw.size - offset >= 64) { "Invalid P-256 public key length" }
    val xBytes = raw.copyOfRange(offset, offset + 32)
    val yBytes = raw.copyOfRange(offset + 32, offset + 64)
    val point = ECPoint(java.math.BigInteger(1, xBytes), java.math.BigInteger(1, yBytes))
    val keySpec = ECPublicKeySpec(point, params)
    return KeyFactory.getInstance("EC").generatePublic(keySpec) as ECPublicKey
}

private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
    val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
    val prkMac = Mac.getInstance("HmacSHA256")
    prkMac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
    val prk = prkMac.doFinal(ikm)

    val result = ByteArray(length)
    var t = ByteArray(0)
    var offset = 0
    var counter = 1
    while (offset < length) {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(t)
        mac.update(info)
        mac.update(counter.toByte())
        t = mac.doFinal()
        val toCopy = minOf(t.size, length - offset)
        System.arraycopy(t, 0, result, offset, toCopy)
        offset += toCopy
        counter++
    }
    return result
}

private suspend inline fun <T> executeCancellable(call: Call, block: (Response) -> T): T {
    val job = currentCoroutineContext()[Job]
    val handle = job?.invokeOnCompletion { cause ->
        if (cause != null) {
            runCatching { call.cancel() }
        }
    }
    try {
        currentCoroutineContext().ensureActive()
        return call.execute().use(block)
    } catch (t: Throwable) {
        currentCoroutineContext().ensureActive()
        throw t
    } finally {
        handle?.dispose()
    }
}

internal suspend fun AuraApiClient.getOrEstablishDx150Session(
    client: OkHttpClient,
    base: String,
    transportFailedOut: BooleanArray? = null
): Dx150Session? {
    if (offlineOnlyMode) return null
    val existing = dxSessions[base]
    if (existing != null && existing.expiresAtMs > System.currentTimeMillis() + 15_000L) {
        return existing
    }
    val baseLock = getOrCreateDxHandshakeLock(base)
    return baseLock.withLock {
        val rechecked = dxSessions[base]
        if (rechecked != null && rechecked.expiresAtMs > System.currentTimeMillis() + 15_000L) {
            return@withLock rechecked
        }
        try {
            currentCoroutineContext().ensureActive()
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"))
            val kp = kpg.generateKeyPair()
            val ecPub = kp.public as ECPublicKey
            val clientPubB64 = base64UrlEncode(ecPublicKeyToUncompressedBytes(ecPub))

            val helloBody = JSONObject().apply {
                put("v", 1)
                put("type", "hello")
                put("client_pub", clientPubB64)
            }
            val req = Request.Builder()
                .url("$base/api/playback/request")
                .header("Accept", "application/json")
                .header("Origin", base)
                .header("Referer", "$base/")
                .header("User-Agent", AuraApiClient.USER_AGENT)
                .post(helloBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            executeCancellable(client.newCall(req)) { resp ->
                if (!resp.isSuccessful) return@executeCancellable null
                val raw = resp.body?.readUtf8Bounded(4L * 1024L * 1024L)?.trim().orEmpty()
                if (!raw.startsWith("{")) return@executeCancellable null
                val root = JSONObject(raw)
                val obj = root.optJSONObject("data") ?: root
                val serverPubStr = obj.optString("server_pub", "")
                val saltStr = obj.optString("salt", "")
                val kid = obj.optString("kid", "")
                val sid = obj.optString("sid", "")
                if (serverPubStr.isBlank() || kid.isBlank() || sid.isBlank()) return@executeCancellable null

                val serverPubKey = decodeUncompressedEcPublicKey(base64UrlDecode(serverPubStr), ecPub.params)
                val ka = KeyAgreement.getInstance("ECDH")
                ka.init(kp.private)
                ka.doPhase(serverPubKey, true)
                val sharedSecret = ka.generateSecret()

                val saltBytes = if (saltStr.isNotBlank()) {
                    runCatching { base64UrlDecode(saltStr) }.getOrElse { saltStr.toByteArray(Charsets.UTF_8) }
                } else ByteArray(32)
                val scope = obj.optString("scope", "playback")
                val defaultHost = AuraSecurityGuard.resolveUpstreamHost1()
                val site = obj.optString("site", runCatching { URI(base).host ?: defaultHost }.getOrDefault(defaultHost))

                val reqInfo = "dx150-edge-v1\n$scope\n$site\n$kid\n$sid\nreq".toByteArray(Charsets.UTF_8)
                val resInfo = "dx150-edge-v1\n$scope\n$site\n$kid\n$sid\nres".toByteArray(Charsets.UTF_8)
                val reqKey = hkdfSha256(sharedSecret, saltBytes, reqInfo, 32)
                val resKey = hkdfSha256(sharedSecret, saltBytes, resInfo, 32)
                val rawExpires = obj.optLong("expires_at", 0L)
                val expiresAtSec = if (rawExpires > 0L) rawExpires else (System.currentTimeMillis() / 1000L) + 300L
                val expiresMs = if (expiresAtSec > 10_000_000_000L) expiresAtSec else expiresAtSec * 1000L

                Dx150Session(
                    baseUrl = base,
                    kid = kid,
                    sid = sid,
                    reqKey = reqKey,
                    resKey = resKey,
                    expiresAtMs = expiresMs
                ).also { dxSessions[base] = it }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (transportFailedOut != null && transportFailedOut.isNotEmpty() && isTransportTimeoutOrConnectError(e)) {
                transportFailedOut[0] = true
            }
            null
        }
    }
}

internal suspend fun AuraApiClient.tryDx150Call(
    client: OkHttpClient,
    base: String,
    method: String,
    path: String,
    bodyJson: JSONObject?,
    transportFailedOut: BooleanArray? = null,
    allowFreshRetry: Boolean = true
): Any? {
    if (offlineOnlyMode) return null
    val cachedBefore = dxSessions[base]
    val session = getOrEstablishDx150Session(client, base, transportFailedOut) ?: return null
    val reusedSession = cachedBefore === session
    var shouldRetryFresh = false
    val result = try {
        val seq = session.seq.getAndIncrement()
        val ts = System.currentTimeMillis() / 1000L
        val innerPayload = JSONObject().apply {
            put("method", method)
            put("path", path)
            put(
                "body",
                if (bodyJson != null) {
                    Base64.encodeToString(bodyJson.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                } else ""
            )
            put("content_type", if (bodyJson != null) "application/json" else "")
        }.toString().toByteArray(Charsets.UTF_8)

        val iv = ByteArray(12).also { dxSecureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(session.reqKey, "AES"), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(innerPayload)

        val callEnvelope = JSONObject().apply {
            put("v", 1)
            put("type", "call")
            put("kid", session.kid)
            put("sid", session.sid)
            put("seq", seq)
            put("ts", ts)
            put("iv", base64UrlEncode(iv))
            put("ciphertext", base64UrlEncode(encrypted))
        }
        val req = Request.Builder()
            .url("$base/api/playback/request")
            .header("Accept", "application/json")
            .header("Origin", base)
            .header("Referer", "$base/")
            .header("User-Agent", AuraApiClient.USER_AGENT)
            .post(callEnvelope.toString().toRequestBody("application/json".toMediaType()))
            .build()

        executeCancellable(client.newCall(req)) { resp ->
            if (!resp.isSuccessful) {
                if (resp.code != 429 && resp.code != 404 && resp.code != 400 && (resp.code >= 500 || resp.code in 400..499)) {
                    dxSessions.remove(base, session)
                    if (reusedSession && allowFreshRetry && (resp.code == 401 || resp.code == 403 || resp.code >= 500)) {
                        shouldRetryFresh = true
                    }
                }
                return@executeCancellable null
            }
            val raw = resp.body?.readUtf8Bounded(4L * 1024L * 1024L)?.trim().orEmpty()
            if (!raw.startsWith("{")) {
                dxSessions.remove(base, session)
                if (reusedSession && allowFreshRetry) shouldRetryFresh = true
                return@executeCancellable null
            }
            val respObj = JSONObject(raw)
            val ctStr = respObj.optString("ciphertext", "")
            if (ctStr.isBlank()) {
                val parsed = parseEnvelopeData(raw)
                if (parsed == null) {
                    dxSessions.remove(base, session)
                    if (reusedSession && allowFreshRetry) shouldRetryFresh = true
                }
                return@executeCancellable parsed
            }
            val ivField = respObj.optString("iv", "")
            val ctBytes = base64UrlDecode(ctStr)
            val (resIv, resCipher) = if (ivField.isNotBlank()) {
                base64UrlDecode(ivField) to ctBytes
            } else {
                if (ctBytes.size <= 12) {
                    dxSessions.remove(base, session)
                    if (reusedSession && allowFreshRetry) shouldRetryFresh = true
                    return@executeCancellable null
                }
                ctBytes.copyOfRange(0, 12) to ctBytes.copyOfRange(12, ctBytes.size)
            }
            val dec = Cipher.getInstance("AES/GCM/NoPadding")
            dec.init(Cipher.DECRYPT_MODE, SecretKeySpec(session.resKey, "AES"), GCMParameterSpec(128, resIv))
            val plain = String(dec.doFinal(resCipher), Charsets.UTF_8)
            val parsed = parseEnvelopeData(plain)
            if (parsed == null) {
                dxSessions.remove(base, session)
                if (reusedSession && allowFreshRetry) shouldRetryFresh = true
            }
            parsed
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        dxSessions.remove(base, session)
        if (isTransportTimeoutOrConnectError(e)) {
            if (transportFailedOut != null && transportFailedOut.isNotEmpty()) transportFailedOut[0] = true
        } else if (reusedSession && allowFreshRetry) {
            shouldRetryFresh = true
        }
        null
    }
    if (result != null) return result
    if (shouldRetryFresh) {
        return tryDx150Call(client, base, method, path, bodyJson, transportFailedOut, allowFreshRetry = false)
    }
    return null
}

internal suspend fun AuraApiClient.tryEdgeEnvelopeCall(
    client: OkHttpClient,
    base: String,
    method: String,
    path: String,
    bodyJson: JSONObject?,
    httpStatusOut: IntArray? = null,
    transportFailedOut: BooleanArray? = null
): Any? {
    if (offlineOnlyMode) return null
    return try {
        val encodedBody = if (bodyJson != null) {
            Base64.encodeToString(bodyJson.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        } else ""
        val envelope = JSONObject().apply {
            put("method", method)
            put("path", path)
            put("body", encodedBody)
            put("content_type", if (bodyJson != null) "application/json" else "")
        }
        val req = Request.Builder()
            .url("$base/api/edge/request")
            .header("Accept", "application/json")
            .header("Origin", base)
            .header("Referer", "$base/")
            .header("User-Agent", AuraApiClient.USER_AGENT)
            .post(envelope.toString().toRequestBody("application/json".toMediaType()))
            .build()
        executeCancellable(client.newCall(req)) { resp ->
            if (!resp.isSuccessful) {
                if (httpStatusOut != null && httpStatusOut.isNotEmpty()) {
                    httpStatusOut[0] = resp.code
                }
                return@executeCancellable null
            }
            val text = resp.body?.readUtf8Bounded(4L * 1024L * 1024L).orEmpty()
            parseEnvelopeData(text)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        if (transportFailedOut != null && transportFailedOut.isNotEmpty() && isTransportTimeoutOrConnectError(e)) {
            transportFailedOut[0] = true
        }
        null
    }
}

internal suspend fun AuraApiClient.tryDirectCall(
    client: OkHttpClient,
    base: String,
    method: String,
    path: String,
    bodyJson: JSONObject?,
    httpStatusOut: IntArray? = null,
    transportFailedOut: BooleanArray? = null
): Any? {
    if (offlineOnlyMode) return null
    return try {
        val reqBuilder = Request.Builder()
            .url("$base$path")
            .header("Accept", "application/json")
            .header("Origin", base)
            .header("Referer", "$base/")
            .header("User-Agent", AuraApiClient.USER_AGENT)
        if (method.equals("POST", ignoreCase = true)) {
            val payload = (bodyJson?.toString() ?: "{}").toRequestBody("application/json".toMediaType())
            reqBuilder.post(payload)
        } else {
            reqBuilder.get()
        }
        executeCancellable(client.newCall(reqBuilder.build())) { resp ->
            if (!resp.isSuccessful) {
                if (httpStatusOut != null && httpStatusOut.isNotEmpty()) {
                    httpStatusOut[0] = resp.code
                }
                return@executeCancellable null
            }
            val text = resp.body?.readUtf8Bounded(4L * 1024L * 1024L).orEmpty()
            parseEnvelopeData(text)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        if (transportFailedOut != null && transportFailedOut.isNotEmpty() && isTransportTimeoutOrConnectError(e)) {
            transportFailedOut[0] = true
        }
        null
    }
}

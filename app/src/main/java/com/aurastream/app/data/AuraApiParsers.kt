package com.aurastream.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * JSON envelope, catalog card, playback, subtitle, and community post parsers
 * extracted from AuraApiClient for modularity and faster incremental builds.
 * This App Created by AAA. All rights reserved.
 */
private val playbackJsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JSONObject?.cleanStr(vararg keys: String): String {
    if (this == null) return ""
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val value = opt(key)
        if (value == null || value === JSONObject.NULL || value is JSONObject || value is JSONArray) continue
        val raw = value.toString().trim()
        if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true) && !raw.equals("undefined", ignoreCase = true)) {
            return raw
        }
    }
    return ""
}

internal fun JsonObject?.cleanJsonStr(vararg keys: String): String {
    if (this == null) return ""
    for (key in keys) {
        val elem = this[key] ?: continue
        if (elem is JsonNull || elem !is JsonPrimitive) continue
        val raw = elem.content.trim()
        if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true) && !raw.equals("undefined", ignoreCase = true)) {
            return raw
        }
    }
    return ""
}

internal fun JsonObject?.cleanJsonInt(vararg keys: String, default: Int = 0): Int {
    if (this == null) return default
    for (key in keys) {
        val elem = this[key] as? JsonPrimitive ?: continue
        if (elem is JsonNull) continue
        elem.intOrNull?.let { return it }
        elem.doubleOrNull
            ?.takeIf { it.isFinite() && it >= Int.MIN_VALUE.toDouble() && it <= Int.MAX_VALUE.toDouble() }
            ?.toInt()
            ?.let { return it }
    }
    return default
}

internal fun JsonObject?.cleanJsonDouble(vararg keys: String, default: Double = 0.0): Double {
    if (this == null) return default
    for (key in keys) {
        val elem = this[key] as? JsonPrimitive ?: continue
        if (elem is JsonNull) continue
        elem.doubleOrNull?.takeIf { it.isFinite() }?.let { return it }
    }
    return default
}

internal fun parseEnvelopeData(rawText: String): Any? {
    val trimmed = rawText.removePrefix("\uFEFF").trim()
    if (trimmed.isEmpty()) return null
    return try {
        when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                if (obj.has("status")) {
                    val statusRaw = obj.opt("status")
                    val msg = obj.optString("msg", "").trim()
                    val message = obj.optString("message", "").trim()
                    val errText = obj.optString("error", "").ifBlank { obj.optString("err", "") }.trim()
                    val hasErrorField = errText.isNotEmpty() ||
                        (msg.isNotEmpty() && !msg.equals("ok", ignoreCase = true) && !msg.equals("success", ignoreCase = true)) ||
                        (message.isNotEmpty() && !message.equals("ok", ignoreCase = true) && !message.equals("success", ignoreCase = true))
                    val dataVal = obj.opt("data")
                    val hasData = dataVal != null && dataVal != JSONObject.NULL
                    val hasEntityKeys = obj.has("id") || obj.has("title") || obj.has("episodes") ||
                        obj.has("videos") || obj.has("url") || obj.has("list")
                    val isSuccess = when (statusRaw) {
                        is Number -> {
                            val s = statusRaw.toInt()
                            when {
                                s < 0 || s >= 400 -> false
                                s == 1 || s == 200 -> hasData || !hasErrorField
                                s == 0 -> hasData && !hasErrorField
                                else -> false
                            }
                        }
                        is String -> {
                            val st = statusRaw.trim().lowercase(Locale.ROOT)
                            when (st) {
                                "ok", "success", "1", "200", "true" -> hasData || !hasErrorField
                                "error", "fail", "failed", "false", "0", "denied", "forbidden" -> false
                                else -> !hasData && !hasErrorField && hasEntityKeys
                            }
                        }
                        is Boolean -> statusRaw && (hasData || !hasErrorField)
                        else -> false
                    }
                    if (isSuccess) {
                        if (hasData) dataVal else obj
                    } else {
                        null
                    }
                } else if (obj.has("code")) {
                    val code = obj.optInt("code", -1)
                    if (code == 0 || code == 200 || code == 1) {
                        obj.opt("data")?.takeIf { it != JSONObject.NULL } ?: obj
                    } else {
                        null
                    }
                } else {
                    obj
                }
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}

internal fun extractArray(payload: Any?): JSONArray? {
    if (payload == null) return null
    if (payload is JSONArray) return payload
    if (payload is JSONObject) {
        for (key in listOf("items", "list", "videos", "records", "rows", "ranks", "topics", "tags", "categories", "groups", "posts", "comments", "hot")) {
            val arr = payload.optJSONArray(key)
            if (arr != null) return arr
        }
        val nested = payload.opt("data")
        if (nested is JSONArray) return nested
        if (nested is JSONObject) return extractArray(nested)
    }
    return null
}

internal fun extractVideoArray(payload: Any?): JSONArray? {
    if (payload == null) return null
    if (payload is JSONArray) return payload
    if (payload is JSONObject) {
        for (key in listOf("videos", "items", "list", "records", "rows", "ranks")) {
            val arr = payload.optJSONArray(key)
            if (arr != null) return arr
        }
        val videosObj = payload.optJSONObject("videos")
        if (videosObj != null) return extractVideoArray(videosObj)
        val nested = payload.opt("data")
        if (nested is JSONArray) return nested
        if (nested is JSONObject) return extractVideoArray(nested)
        val topicObj = payload.optJSONObject("topic") ?: payload.optJSONObject("tag")
        if (topicObj != null) return extractVideoArray(topicObj)
    }
    return null
}

internal fun resolveVideoEntityId(item: JSONObject): Int {
    val explicitVid = item.optInt("video_id", item.optInt("drama_id", item.optInt("vid", 0)))
    if (explicitVid > 0) return explicitVid
    val nestedVid = item.optJSONObject("video")?.optInt("id", 0) ?: 0
    if (nestedVid > 0) return nestedVid
    return item.optInt("id", 0)
}

internal fun isNonVideoMetadataObject(item: JSONObject): Boolean {
    val hasVideoSignals = item.has("video_id") ||
        item.has("drama_id") ||
        item.has("episode_count") ||
        item.has("episodes_count") ||
        item.has("total_episodes") ||
        item.has("video_url") ||
        item.has("play_url") ||
        item.has("cate") ||
        item.has("category_slug") ||
        item.has("is_finished") ||
        item.has("video")
    if (hasVideoSignals) return false
    return item.has("video_count") || item.has("hot_score") || item.has("tags") && item.optJSONArray("tags")?.optJSONObject(0)?.has("slug") == true
}

internal fun parseRawTags(item: JSONObject): List<String> {
    val out = mutableListOf<String>()
    val tagsArr = item.optJSONArray("tags") ?: item.optJSONArray("tag_list")
    if (tagsArr != null) {
        for (i in 0 until tagsArr.length()) {
            val raw = tagsArr.opt(i)
            val name = when (raw) {
                is JSONObject -> raw.cleanStr("name", "title")
                is String -> raw.trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
                else -> ""
            }
            if (name.isNotBlank()) out.add(name.trim())
        }
    } else {
        val tagStr = item.cleanStr("tags")
        if (tagStr.isNotBlank()) {
            tagStr.split(",", "，", "/", " ").map { it.trim() }.filter { it.isNotBlank() }.forEach {
                out.add(it)
            }
        }
    }
    return out.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }
}

internal fun parseTags(item: JSONObject): List<String> {
    return parseRawTags(item)
        .map { DramaTranslator.formatDramaTag(it).trim() }
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase(Locale.ROOT) }
}

internal fun AuraApiClient.parseAuthor(item: JSONObject): Author {
    val authorObj = item.optJSONObject("author") ?: item.optJSONObject("user")
    val rawName = authorObj.cleanStr("name", "nickname")
        .ifBlank { item.cleanStr("author_name", "creator_name") }
    return Author(
        id = authorObj?.optInt("id", item.optInt("author_id", 0)) ?: item.optInt("author_id", 0),
        name = DramaTranslator.formatDramaAuthor(rawName.ifBlank { "Creator" }),
        avatar = resolveMediaUrl(authorObj.cleanStr("avatar", "avatar_url", "head_img")),
        followers = authorObj?.optInt("followers", authorObj.optInt("fans_count", 0)) ?: 0
    )
}

internal fun AuraApiClient.extractCoverUrl(item: JSONObject): String {
    val flatRaw = item.cleanStr(
        "cover",
        "cover_url",
        "vertical_cover",
        "poster",
        "poster_url",
        "thumb",
        "thumb_url",
        "thumbnail",
        "cover_img",
        "cover_path",
        "thumb_img",
        "pic",
        "pic_url",
        "vod_pic",
        "litpic",
        "img",
        "img_url",
        "image",
        "image_url",
        "horizontal_cover",
        "banner"
    )
    val raw = if (flatRaw.isNotBlank()) {
        flatRaw
    } else {
        item.optJSONObject("cover")?.cleanStr("url", "src", "path", "img").orEmpty()
            .ifBlank { item.optJSONObject("poster")?.cleanStr("url", "src", "path", "img").orEmpty() }
            .ifBlank { item.optJSONObject("thumb")?.cleanStr("url", "src", "path", "img").orEmpty() }
    }
    return resolveMediaUrl(raw)
}

internal fun AuraApiClient.parseVideoCards(payload: Any?, fallbackCate: String = "ai-duanju"): List<VideoCard> {
    val items = extractVideoArray(payload) ?: return emptyList()
    val out = mutableListOf<VideoCard>()
    for (i in 0 until items.length()) {
        val rawItem = items.optJSONObject(i) ?: continue
        if (isNonVideoMetadataObject(rawItem)) continue
        val item = rawItem.optJSONObject("video") ?: rawItem
        val id = resolveVideoEntityId(rawItem)
        val rawTitle = item.cleanStr("title", "name").ifBlank { rawItem.cleanStr("title", "name") }
        if (id <= 0 || rawTitle.isBlank()) continue
        val rawTags = parseRawTags(item).ifEmpty { parseRawTags(rawItem) }
        val tags = rawTags
            .map { DramaTranslator.formatDramaTag(it).trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
        val epCount = item.optInt(
            "episode_count",
            item.optInt("episodes_count", item.optInt("total_episodes", rawItem.optInt("episode_count", 1)))
        ).coerceAtLeast(1)
        val totalEp = item.optInt("total_episodes", epCount).coerceAtLeast(epCount)
        val scoreVal = item.optDouble("score", item.optDouble("rating", rawItem.optDouble("score", 0.0)))
            .let { if (it.isNaN() || it <= 0.0) 0.0 else it }
        val cateVal = item.cleanStr("cate", "category_slug", "category")
            .ifBlank { rawItem.cleanStr("cate", "category_slug", "category") }
            .ifBlank { fallbackCate }
        val coverUrl = extractCoverUrl(item).ifBlank { extractCoverUrl(rawItem) }
        val titleText = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
        val rawDescStr = item.cleanStr("description", "intro", "desc", "summary")
            .ifBlank { rawItem.cleanStr("description", "intro", "desc", "summary") }
        val countsObj = item.optJSONObject("counts") ?: rawItem.optJSONObject("counts")
        out.add(
            VideoCard(
                id = id,
                title = titleText,
                cover = coverUrl,
                description = DramaTranslator.formatDramaDesc(rawDescStr),
                tags = tags,
                score = scoreVal,
                episodeCount = epCount,
                totalEpisodes = totalEp,
                duration = item.cleanStr("duration"),
                hot = parseCountMetric(item, rawItem, countsObj, "hot", "views", "play_count"),
                likeCount = parseCountMetric(item, rawItem, countsObj, "like_count", "likes", "like"),
                collectCount = parseCountMetric(item, rawItem, countsObj, "collect_count", "fav_count", "collect"),
                commentCount = parseCountMetric(item, rawItem, countsObj, "comment_count", "comments", "comment"),
                isFinished = item.optBoolean("is_finished", item.optInt("is_finished", 1) == 1),
                isOriginal = item.optInt("is_original", rawItem.optInt("is_original", 0)),
                cate = cateVal,
                author = parseAuthor(item),
                rawTitle = DramaTranslator.normalizeRawTitleKey(rawTitle),
                rawDescription = DramaTranslator.normalizeRawDescKey(rawDescStr),
                rawTags = rawTags
            )
        )
    }
    return out.distinctBy { it.id }
}

internal fun parseCountMetric(
    primary: JSONObject,
    fallback: JSONObject? = null,
    countsObj: JSONObject? = null,
    vararg keys: String
): Int {
    for (k in keys) {
        if (primary.has(k) && !primary.isNull(k)) {
            val v = primary.optInt(k, -1)
            if (v >= 0) return v
        }
    }
    if (countsObj != null) {
        for (k in keys) {
            if (countsObj.has(k) && !countsObj.isNull(k)) {
                val v = countsObj.optInt(k, -1)
                if (v >= 0) return v
            }
        }
    }
    if (fallback != null && fallback !== primary) {
        for (k in keys) {
            if (fallback.has(k) && !fallback.isNull(k)) {
                val v = fallback.optInt(k, -1)
                if (v >= 0) return v
            }
        }
    }
    return 0
}

private fun parseSubtitlesJson(obj: JsonObject): List<SubtitleCue> {
    val arr = (obj["subtitles"] as? JsonArray) ?: (obj["captions"] as? JsonArray) ?: return emptyList()
    val out = mutableListOf<SubtitleCue>()
    for (elem in arr) {
        val cue = elem as? JsonObject ?: continue
        val rawText = cue.cleanJsonStr("text", "content", "caption", "line")
        if (rawText.isBlank()) continue
        val text = DramaTranslator.formatCommentText(rawText)
            .ifBlank { DramaTranslator.stripEmojis(rawText).trim() }
        if (text.isBlank()) continue
        val rawStartSec = cue.cleanJsonDouble("start", "startSec", "start_sec", default = -1.0)
        val start = if (rawStartSec >= 0.0) {
            rawStartSec
        } else {
            (cue.cleanJsonDouble("startMs", "start_ms", default = 0.0) / 1000.0).coerceAtLeast(0.0)
        }
        val rawEndSec = cue.cleanJsonDouble("end", "endSec", "end_sec", default = -1.0)
        val rawEnd = if (rawEndSec >= 0.0) {
            rawEndSec
        } else {
            val rawEndMs = cue.cleanJsonDouble("endMs", "end_ms", default = -1.0)
            if (rawEndMs >= 0.0) rawEndMs / 1000.0 else start + 3.0
        }
        val end = maxOf(rawEnd, start + 0.6)
        out.add(SubtitleCue(startSec = start, endSec = end, text = text))
    }
    return out
}

internal fun AuraApiClient.parsePlaybackJsonImpl(id: Int, epNum: Int, rawJson: String): PlayInfo? {
    val rootObj = runCatching { playbackJsonParser.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
        ?: return null
    val obj = (rootObj["playback"] as? JsonObject)
        ?: (rootObj["episode"] as? JsonObject)
        ?: rootObj
    val streams = obj["streams"] as? JsonObject
    var mainStream = resolveMediaUrl(
        streams.cleanJsonStr("main", "hls", "m3u8", "default", "hd", "sd", "play_url", "video_url", "url", "mp4")
            .ifBlank { obj.cleanJsonStr("video_url", "play_url", "hls", "m3u8", "url", "src", "mp4") }
    )
    var hevcStream = resolveMediaUrl(
        streams.cleanJsonStr("hevc", "hls_hevc", "h265", "video_url_hevc")
            .ifBlank { obj.cleanJsonStr("video_url_hevc", "hevc_url", "hevc", "h265") }
    )

    // Support array-shaped streams/sources/urls payloads
    if (mainStream.isBlank() || hevcStream.isBlank()) {
        val arr = (obj["streams"] as? JsonArray)
            ?: (obj["sources"] as? JsonArray)
            ?: (obj["urls"] as? JsonArray)
        if (arr != null) {
            for (entry in arr) {
                when (entry) {
                    is JsonPrimitive -> {
                        if (entry is JsonNull) continue
                        val resolved = resolveMediaUrl(entry.content)
                        if (mainStream.isBlank() && resolved.startsWith("http")) mainStream = resolved
                    }
                    is JsonObject -> {
                        val resolved = resolveMediaUrl(entry.cleanJsonStr("url", "src", "play_url", "hls", "video_url"))
                        if (!resolved.startsWith("http")) continue
                        val codec = entry.cleanJsonStr("codec", "format", "name", "type").lowercase(Locale.ROOT)
                        if ((codec.contains("hevc") || codec.contains("265")) && hevcStream.isBlank()) {
                            hevcStream = resolved
                        } else if (mainStream.isBlank()) {
                            mainStream = resolved
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    val chosen = if (preferHevc && hevcStream.startsWith("http")) {
        hevcStream
    } else {
        mainStream.ifBlank { hevcStream }
    }
    if (!chosen.startsWith("http")) return null

    val headers = mutableMapOf<String, String>()
    val cdn = (obj["cdn"] as? JsonObject) ?: (rootObj["cdn"] as? JsonObject)
    if (cdn != null) {
        val authKey = cdn.cleanJsonStr("authKey", "auth_key")
        val authValue = cdn.cleanJsonStr("authValue", "auth_value", "token")
        if (authKey.isNotBlank() && authValue.isNotBlank()) {
            headers[authKey] = authValue
        }
    }
    for (headerObj in listOfNotNull(
        cdn?.get("headers") as? JsonObject,
        obj["headers"] as? JsonObject,
        rootObj["headers"] as? JsonObject
    )) {
        for (k in headerObj.keys) {
            val v = headerObj.cleanJsonStr(k)
            if (v.isNotBlank()) headers[k] = v
        }
    }
    val fallbackStream = when {
        chosen == hevcStream && mainStream.startsWith("http") && mainStream != hevcStream -> mainStream
        chosen == mainStream && hevcStream.startsWith("http") && hevcStream != mainStream -> hevcStream
        else -> ""
    }
    val title = DramaTranslator.formatDramaTitle(obj.cleanJsonStr("title", "name").ifBlank { "Episode $epNum" })
    return PlayInfo(
        id = id,
        epNum = obj.cleanJsonInt("ep_num", default = epNum).coerceAtLeast(1),
        duration = obj.cleanJsonInt("duration", "declaredDuration", default = 0).coerceAtLeast(0),
        title = title,
        videoUrl = chosen,
        videoUrlHevc = hevcStream,
        fallbackVideoUrl = fallbackStream,
        subtitles = parseSubtitlesJson(obj),
        headers = headers
    )
}

private val HTML_VIDEO_ATTR_REGEX = Regex(
    """<(?:video|source)\b[^>]*\b(?:src|data-src|data-url|data-video|data-hls|data-m3u8)\s*=\s*(?:["']([^"']+)["']|([^\s>"']+))""",
    RegexOption.IGNORE_CASE
)
private val HTML_DIRECT_MEDIA_URL_REGEX = Regex(
    """https?:(?://|\\?/\\?/)[^\s"'<>]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>]*)?""",
    RegexOption.IGNORE_CASE
)
private val HTML_IMG_SRC_REGEX = Regex(
    """<img\b[^>]*\b(?:src|data-src|data-original|data-lazy-src)\s*=\s*(?:["']([^"']+)["']|([^\s>"']+))""",
    RegexOption.IGNORE_CASE
)
private val POST_IMAGE_ARRAY_KEYS = arrayOf(
    "images", "pics", "pic_list", "img_list", "gallery", "photos", "photo_list", "image_urls", "imgs"
)
private val VIDEO_URL_KEYS = arrayOf(
    "video_url", "play_url", "hls_url", "m3u8_url", "m3u8", "mp4_url", "stream_url", "media_url", "video_src", "video_url_hevc"
)
private val IMAGE_URL_KEYS = arrayOf(
    "url", "src", "img", "img_url", "image", "image_url", "pic", "pic_url", "path", "cover", "cover_url"
)

private fun isLikelyVideoMediaUrl(url: String): Boolean {
    val lower = url.lowercase(Locale.ROOT).substringBefore('?')
    return lower.endsWith(".m3u8") ||
        lower.endsWith(".mp4") ||
        lower.endsWith(".mov") ||
        lower.endsWith(".webm") ||
        lower.endsWith(".flv")
}

private fun isLikelyImageMediaUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isBlank()) return false
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.startsWith("data:image/svg") || lower.startsWith("javascript:")) return false
    if (isLikelyVideoMediaUrl(lower)) return false
    return lower.startsWith("http://") ||
        lower.startsWith("https://") ||
        lower.startsWith("/") ||
        lower.startsWith("data:image/")
}

private fun decodeEmbeddedMediaUrl(raw: String): String =
    raw.replace("\\/", "/")
        .replace("&amp;", "&")
        .replace("&#38;", "&")
        .replace("&#x26;", "&")
        .trim()

internal fun extractEmbeddedVideoUrlFromHtml(html: String): String {
    if (html.isBlank()) return ""
    HTML_VIDEO_ATTR_REGEX.find(html)?.let { match ->
        val raw = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: match.groupValues.getOrNull(2).orEmpty()
        val unescaped = decodeEmbeddedMediaUrl(raw)
        if (unescaped.isNotBlank()) return unescaped
    }
    HTML_DIRECT_MEDIA_URL_REGEX.find(html)?.value?.let { decodeEmbeddedMediaUrl(it) }?.takeIf { it.isNotBlank() }?.let {
        return it
    }
    return ""
}

internal fun extractEmbeddedImageUrlsFromHtml(html: String): List<String> {
    if (html.isBlank()) return emptyList()
    val out = LinkedHashSet<String>()
    for (match in HTML_IMG_SRC_REGEX.findAll(html)) {
        val raw = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: match.groupValues.getOrNull(2).orEmpty()
        val unescaped = decodeEmbeddedMediaUrl(raw)
        if (isLikelyImageMediaUrl(unescaped)) {
            out.add(unescaped)
        }
    }
    return out.toList()
}

internal fun extractEmbeddedImageUrlFromHtml(html: String): String {
    return extractEmbeddedImageUrlsFromHtml(html).firstOrNull().orEmpty()
}

private fun AuraApiClient.extractPostImageUrls(
    item: JSONObject,
    nestedVideo: JSONObject?,
    mediaArrays: List<org.json.JSONArray>,
    rawContent: String,
    rawDesc: String
): List<String> {
    val out = LinkedHashSet<String>()
    fun addIfImage(raw: String) {
        val cleaned = raw.replace("\\/", "/").trim()
        if (isLikelyImageMediaUrl(cleaned)) {
            val resolved = resolveMediaUrl(cleaned)
            if (resolved.isNotBlank()) out.add(resolved)
        }
    }
    for (key in POST_IMAGE_ARRAY_KEYS) {
        val arr = item.optJSONArray(key)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                when (val entry = arr.opt(i)) {
                    is String -> addIfImage(entry)
                    is JSONObject -> {
                        val candidate = entry.cleanStr(*IMAGE_URL_KEYS)
                        if (candidate.isNotBlank()) addIfImage(candidate)
                    }
                }
            }
        } else {
            val rawStr = item.cleanStr(key)
            if (rawStr.isNotBlank()) {
                rawStr.split(',', '，', ';').forEach { addIfImage(it) }
            }
        }
    }
    for (arr in mediaArrays) {
        for (i in 0 until arr.length()) {
            when (val entry = arr.opt(i)) {
                is String -> addIfImage(entry)
                is JSONObject -> {
                    val mediaType = entry.cleanStr("type", "kind", "media_type", "mime", "format").lowercase(Locale.ROOT)
                    if (mediaType.contains("video") || mediaType.contains("mp4") || mediaType.contains("m3u8")) continue
                    val candidate = entry.cleanStr(*IMAGE_URL_KEYS)
                    if (candidate.isNotBlank()) addIfImage(candidate)
                }
            }
        }
    }
    nestedVideo?.let { extractCoverUrl(it) }?.takeIf { it.isNotBlank() }?.let { out.add(it) }
    extractEmbeddedImageUrlsFromHtml(rawContent).forEach { addIfImage(it) }
    extractEmbeddedImageUrlsFromHtml(rawDesc).forEach { addIfImage(it) }
    return out.toList()
}

internal fun AuraApiClient.parsePostItemJson(item: JSONObject, fallbackId: Int = 0): PostItem? {
    val rawId = item.optInt("id", 0)
    val id = if (rawId > 0) rawId else fallbackId
    val rawTitle = DramaTranslator.stripHtmlToCleanText(item.cleanStr("title", "name"))
    val title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
    if (id <= 0 || title.isBlank()) return null
    val rawDesc = item.cleanStr("desc", "summary")
    val rawContent = item.cleanStr("content", "desc", "summary")
    val nestedVideo = item.optJSONObject("video") ?: item.optJSONObject("media")
    val mediaArrays = listOfNotNull(
        item.optJSONArray("videos"),
        item.optJSONArray("attachments"),
        item.optJSONArray("media_list"),
        item.optJSONArray("video_urls"),
        item.optJSONArray("media")
    )
    var firstVideoObj: JSONObject? = null
    var firstArrayVideoUrl = ""
    for (arr in mediaArrays) {
        for (i in 0 until arr.length()) {
            when (val entry = arr.opt(i)) {
                is JSONObject -> {
                    val url = entry.cleanStr(*VIDEO_URL_KEYS, "src", "url")
                    val mediaType = entry.cleanStr("type", "kind", "media_type", "mime").lowercase(Locale.ROOT)
                    if (firstVideoObj == null && (url.isNotBlank() && isLikelyVideoMediaUrl(url) || mediaType.contains("video"))) {
                        firstVideoObj = entry
                    }
                    if (firstArrayVideoUrl.isBlank() && url.isNotBlank() &&
                        (isLikelyVideoMediaUrl(url) || mediaType.contains("video"))
                    ) {
                        firstArrayVideoUrl = url
                    }
                }
                is String -> {
                    val url = entry.trim()
                    if (firstArrayVideoUrl.isBlank() && isLikelyVideoMediaUrl(url) &&
                        (url.startsWith("http", ignoreCase = true) || url.startsWith("/"))
                    ) {
                        firstArrayVideoUrl = url
                    }
                }
            }
        }
    }
    val rawVideoUrl = item.cleanStr(*VIDEO_URL_KEYS)
        .ifBlank { nestedVideo?.cleanStr(*VIDEO_URL_KEYS, "src", "url").orEmpty() }
        .ifBlank { firstArrayVideoUrl }
        .ifBlank { extractEmbeddedVideoUrlFromHtml(rawContent) }
        .ifBlank { extractEmbeddedVideoUrlFromHtml(rawDesc) }
    val resolvedVideoId = item.optInt(
        "video_id",
        item.optInt("drama_id", item.optInt("vid", nestedVideo?.optInt("id", firstVideoObj?.optInt("id", 0) ?: 0) ?: 0))
    )
    val extractedImages = extractPostImageUrls(
        item = item,
        nestedVideo = nestedVideo,
        mediaArrays = mediaArrays,
        rawContent = rawContent,
        rawDesc = rawDesc
    )
    val resolvedCover = extractCoverUrl(item)
        .ifBlank { nestedVideo?.let { extractCoverUrl(it) }.orEmpty() }
        .ifBlank { extractedImages.firstOrNull().orEmpty() }
    val orderedImages = (listOf(resolvedCover) + extractedImages)
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
    val countsObj = item.optJSONObject("counts")
    return PostItem(
        id = id,
        title = title,
        desc = DramaTranslator.formatDramaDesc(rawDesc),
        content = DramaTranslator.formatDramaDesc(rawContent),
        cover = resolvedCover,
        tags = parseTags(item),
        hot = parseCountMetric(item, null, countsObj, "hot", "views", "play_count"),
        videoUrl = resolveMediaUrl(rawVideoUrl),
        videoId = resolvedVideoId,
        author = parseAuthor(item),
        likeCount = parseCountMetric(item, null, countsObj, "like_count", "likes", "like"),
        commentCount = parseCountMetric(item, null, countsObj, "comment_count", "comments", "comment"),
        collectCount = parseCountMetric(item, null, countsObj, "collect_count", "fav_count", "collect"),
        createdAt = DramaTranslator.formatRelativeTime(item.cleanStr("created_at", "publish_time")),
        images = orderedImages,
        rawTitle = DramaTranslator.normalizeRawTitleKey(rawTitle),
        rawDesc = DramaTranslator.normalizeRawDescKey(rawDesc),
        rawContent = DramaTranslator.normalizeRawDescKey(rawContent)
    )
}

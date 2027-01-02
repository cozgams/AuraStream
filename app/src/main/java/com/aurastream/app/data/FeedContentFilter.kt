package com.aurastream.app.data

import java.util.Locale

/**
 * User-controlled feed preference & content filtering engine.
 * Filters or down-ranks catalog items using exact upstream raw tags first (high precision),
 * backed by boundary-safe title/description patterns (avoiding false positives like 男同学/男同事/宅男男友)
 * plus custom user-muted tags and per-video "Not Interested" signals.
 *
 * Zero emojis. Pure Kotlin, fully unit-testable.
 * This App Created by AAA. All rights reserved.
 */
enum class BlContentMode(val label: String, val shortLabel: String) {
    OFF("Show All", "Off"),
    SHOW_LESS("Show Less", "Show Less"),
    HIDE("Hide", "Hide")
}

data class PresetMutedTag(
    val rawTag: String,
    val displayLabel: String,
    val aliases: Set<String> = emptySet()
)

data class FeedContentPreferences(
    val blContentMode: BlContentMode = BlContentMode.HIDE,
    val hiddenTags: Set<String> = emptySet(),
    val dismissedVideoIds: Set<Int> = emptySet(),
    val dislikedTagWeights: Map<String, Double> = emptyMap()
) {
    val activeRuleCount: Int
        get() = (if (blContentMode != BlContentMode.OFF) 1 else 0) +
            hiddenTags.size +
            (if (dismissedVideoIds.isNotEmpty()) 1 else 0)
}

object FeedContentFilter {

    const val MAX_DISMISSED_VIDEO_IDS = 200
    const val MAX_DISLIKED_TAGS = 40
    const val MAX_HIDDEN_TAGS = 40

    /**
     * Curated quick-toggle tags matching actual upstream catalog tags so users can mute
     * any genre/trope cleanly from Settings -> Feed Preferences.
     */
    val PRESET_MUTED_TAGS: List<PresetMutedTag> = listOf(
        PresetMutedTag("性转", "Gender Swap", setOf("xingzhuan", "gender swap")),
        PresetMutedTag("女同", "Girls' Love", setOf("nvtong", "lesbian", "gl", "girls' love", "girls love", "百合")),
        PresetMutedTag("乱伦", "Taboo Family", setOf("luanlun", "taboo family", "chaos ethics")),
        PresetMutedTag("绿帽", "Cuckold", setOf("lvmao", "cuckold")),
        PresetMutedTag("ntr", "NTR", setOf("ntr")),
        PresetMutedTag("sm", "SM", setOf("sm")),
        PresetMutedTag("母子", "Mother & Son", setOf("muzi", "mother & son", "mother and son")),
        PresetMutedTag("父女", "Father & Daughter", setOf("funv", "father & daughter", "father and daughter")),
        PresetMutedTag("熟女", "Mature", setOf("shunv", "mature", "milf")),
        PresetMutedTag("后宫", "Royal Court", setOf("hougong", "harem", "royal court")),
        PresetMutedTag("恐怖", "Horror", setOf("kongbu", "horror")),
        PresetMutedTag("灵异", "Supernatural", setOf("lingyi", "supernatural"))
    )

    // Primary exact upstream tags for Boys' Love / Male-Male content (333/2,628 catalog videos use 男同)
    internal val BL_RAW_TAGS: Set<String> = setOf(
        "男同",
        "耽美",
        "bl",
        "双男主",
        "男男",
        "gay",
        "gv",
        "yaoi",
        "nantong",
        "boys' love",
        "boys love",
        "dual male leads"
    )

    // Boundary-safe backup regex for rare untagged BL titles/descriptions.
    // Explicitly avoids 男同学 (male classmate), 男同事 (male colleague), and 宅男男友 (otaku boyfriend).
    private val BL_TEXT_REGEX = Regex(
        pattern = "(?:男同(?![学事])|(?<!宅)男男(?![友同学事])|耽美|双男主|互攻|攻[xX×]受|强攻|弱受|总受|年下攻|腹黑攻|帝王[sS]?受|暗卫[mM]?攻|掰弯|直男室友|男寝里|断袖|夫夫|男妻|\\b(?:bl|gay|gv|yaoi|boys'\\s*love|boys\\s+love)\\b)",
        option = RegexOption.IGNORE_CASE
    )

    // Overly broad tags that should not be penalized when dismissing a single video with "Not Interested"
    private val GENERIC_DISLIKE_EXCLUSION_TAGS: Set<String> = setOf(
        "现代", "都市", "短剧", "大男主", "大女主", "现代言情", "精选", "热门",
        "modern", "urban", "short drama", "drama", "male lead", "female lead", "modern romance", "curated", "trending", "ai"
    )

    private fun isAsciiWordTerm(s: String): Boolean =
        s.isNotEmpty() && s.all { ch -> ch.code < 128 && (ch.isLetterOrDigit() || ch == ' ' || ch == '\'' || ch == '-' || ch == '&') }

    private fun queryMatchesTermAtBoundary(qLower: String, termLower: String): Boolean {
        if (qLower.isEmpty() || termLower.isEmpty()) return false
        if (qLower == termLower) return true
        if (!isAsciiWordTerm(termLower)) {
            return qLower.contains(termLower)
        }
        val escaped = Regex.escape(termLower)
        val boundaryRegex = Regex("(?<![a-z0-9])$escaped(?![a-z0-9])", RegexOption.IGNORE_CASE)
        if (boundaryRegex.containsMatchIn(qLower)) return true
        // Only allow query-inside-display match when query is a whole token >= 4 chars (avoids "or" -> "horror")
        if (qLower.length >= 4) {
            val qRegex = Regex("(?<![a-z0-9])${Regex.escape(qLower)}(?![a-z0-9])", RegexOption.IGNORE_CASE)
            if (qRegex.containsMatchIn(termLower)) return true
        }
        return false
    }

    fun parseBlContentMode(raw: String?): BlContentMode {
        val clean = raw?.trim().orEmpty()
        return BlContentMode.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: BlContentMode.HIDE
    }

    fun canonicalTagKey(rawOrDisplay: String): String {
        val trimmed = rawOrDisplay.trim().removePrefix("#").trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.ROOT)
        PRESET_MUTED_TAGS.firstOrNull { preset ->
            preset.rawTag.equals(trimmed, ignoreCase = true) ||
                preset.displayLabel.equals(trimmed, ignoreCase = true) ||
                lower in preset.aliases
        }?.let { return it.rawTag.lowercase(Locale.ROOT) }
        if (isBlTag(trimmed)) return "男同"
        val reversed = DramaTranslator.reverseTagLookup(trimmed)
        if (!reversed.isNullOrBlank()) return reversed.trim().lowercase(Locale.ROOT)
        return lower
    }

    fun displayLabelForCanonicalTag(canonicalKey: String): String {
        val clean = canonicalKey.trim()
        if (clean.isEmpty()) return ""
        if (clean == "男同" || clean.equals("bl", ignoreCase = true) || clean.equals("gay", ignoreCase = true)) {
            return "Boys' Love"
        }
        PRESET_MUTED_TAGS.firstOrNull {
            it.rawTag.equals(clean, ignoreCase = true) || clean.lowercase(Locale.ROOT) in it.aliases
        }?.let { return it.displayLabel }
        return DramaTranslator.formatDramaTag(clean).ifBlank { clean }
    }

    fun isBlTag(tag: String): Boolean {
        val norm = tag.trim().removePrefix("#").trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return false
        return norm in BL_RAW_TAGS
    }

    fun isBlTagItem(tag: TagItem): Boolean {
        return isBlTag(tag.rawName) || isBlTag(tag.name) || isBlTag(tag.slug)
    }

    fun isBlText(title: String, rawTitle: String = "", rawDescription: String = "", description: String = ""): Boolean {
        if (rawTitle.isNotBlank() && BL_TEXT_REGEX.containsMatchIn(rawTitle)) return true
        if (title.isNotBlank() && BL_TEXT_REGEX.containsMatchIn(title)) return true
        if (rawDescription.isNotBlank() && BL_TEXT_REGEX.containsMatchIn(rawDescription)) return true
        if (description.isNotBlank() && BL_TEXT_REGEX.containsMatchIn(description)) return true
        return false
    }

    fun isBlContent(video: VideoCard): Boolean {
        if (video.rawTags.any { isBlTag(it) }) return true
        if (video.tags.any { isBlTag(it) }) return true
        return isBlText(
            title = video.title,
            rawTitle = video.rawTitle,
            rawDescription = video.rawDescription,
            description = video.description
        )
    }

    fun isBlContent(rank: RankItem): Boolean {
        if (rank.rawTags.any { isBlTag(it) }) return true
        if (rank.tags.any { isBlTag(it) }) return true
        return isBlText(title = rank.title, rawTitle = rank.rawTitle)
    }

    fun isBlContent(post: PostItem, knownVideos: Map<Int, VideoCard> = emptyMap()): Boolean {
        val linked = if (post.videoId > 0) knownVideos[post.videoId] else null
        if (linked != null && isBlContent(linked)) return true
        if (post.tags.any { isBlTag(it) }) return true
        return isBlText(
            title = post.title,
            rawTitle = post.rawTitle,
            rawDescription = post.rawDesc,
            description = post.desc
        )
    }

    fun isBlQuery(query: String): Boolean {
        val q = query.trim().removePrefix("#").trim()
        if (q.isEmpty()) return false
        if (isBlTag(q)) return true
        return BL_TEXT_REGEX.containsMatchIn(q)
    }

    private fun expandTagTokens(rawTags: List<String>, displayTags: List<String>): Set<String> {
        val tokens = HashSet<String>((rawTags.size + displayTags.size) * 2)
        fun addTag(t: String) {
            val clean = t.trim().removePrefix("#").trim()
            if (clean.isEmpty()) return
            tokens.add(clean.lowercase(Locale.ROOT))
            val canon = canonicalTagKey(clean)
            if (canon.isNotEmpty()) tokens.add(canon)
            val formatted = DramaTranslator.formatDramaTag(clean).trim()
            if (formatted.isNotEmpty()) tokens.add(formatted.lowercase(Locale.ROOT))
        }
        rawTags.forEach(::addTag)
        displayTags.forEach(::addTag)
        return tokens
    }

    fun matchesHiddenTags(
        rawTags: List<String>,
        displayTags: List<String>,
        hiddenTags: Set<String>,
        ignoredHiddenTags: Set<String> = emptySet()
    ): Boolean {
        if (hiddenTags.isEmpty()) return false
        val effectiveHidden = hiddenTags
            .map { canonicalTagKey(it) }
            .filter { it.isNotEmpty() && it !in ignoredHiddenTags }
            .toSet()
        if (effectiveHidden.isEmpty()) return false
        val itemTokens = expandTagTokens(rawTags, displayTags)
        return itemTokens.any { it in effectiveHidden }
    }

    fun isTagMuted(tag: TagItem, prefs: FeedContentPreferences): Boolean {
        if (prefs.blContentMode == BlContentMode.HIDE && isBlTagItem(tag)) return true
        if (prefs.hiddenTags.isEmpty()) return false
        val candidates = listOf(tag.rawName, tag.name, tag.slug)
            .map { canonicalTagKey(it) }
            .filter { it.isNotEmpty() }
        val normalizedHidden = prefs.hiddenTags.map { canonicalTagKey(it) }.toSet()
        return candidates.any { it in normalizedHidden }
    }

    fun isHidden(
        video: VideoCard,
        prefs: FeedContentPreferences,
        ignoredHiddenTags: Set<String> = emptySet(),
        allowBl: Boolean = false
    ): Boolean {
        if (video.id in prefs.dismissedVideoIds) return true
        if (!allowBl && prefs.blContentMode == BlContentMode.HIDE && isBlContent(video)) return true
        if (matchesHiddenTags(video.rawTags, video.tags, prefs.hiddenTags, ignoredHiddenTags)) return true
        return false
    }

    fun isDemoted(
        video: VideoCard,
        prefs: FeedContentPreferences,
        allowBl: Boolean = false
    ): Boolean {
        if (!allowBl && prefs.blContentMode == BlContentMode.SHOW_LESS && isBlContent(video)) return true
        return false
    }

    fun applyToVideos(
        videos: List<VideoCard>,
        prefs: FeedContentPreferences,
        ignoredHiddenTags: Set<String> = emptySet(),
        allowBl: Boolean = false
    ): List<VideoCard> {
        if (videos.isEmpty()) return emptyList()
        if (prefs.blContentMode == BlContentMode.OFF &&
            prefs.hiddenTags.isEmpty() &&
            prefs.dismissedVideoIds.isEmpty()
        ) {
            return videos
        }
        val visible = videos.filterNot { isHidden(it, prefs, ignoredHiddenTags, allowBl) }
        if (prefs.blContentMode != BlContentMode.SHOW_LESS || allowBl) {
            return visible
        }
        val (demoted, normal) = visible.partition { isDemoted(it, prefs, allowBl = false) }
        return if (demoted.isEmpty() || normal.isEmpty()) visible else normal + demoted
    }

    fun applyToSearchResults(
        videos: List<VideoCard>,
        query: String,
        prefs: FeedContentPreferences
    ): List<VideoCard> {
        if (videos.isEmpty()) return emptyList()
        val allowBl = isBlQuery(query)
        val qCanon = canonicalTagKey(query)
        val qLower = query.trim().removePrefix("#").trim().lowercase(Locale.ROOT)
        val ignoredHidden = prefs.hiddenTags
            .map { canonicalTagKey(it) }
            .filter { canon ->
                if (canon.isEmpty()) return@filter false
                if (canon == qCanon) return@filter true
                val display = displayLabelForCanonicalTag(canon).lowercase(Locale.ROOT)
                val presetAliases = PRESET_MUTED_TAGS
                    .firstOrNull { canonicalTagKey(it.rawTag) == canon }
                    ?.aliases
                    .orEmpty()
                queryMatchesTermAtBoundary(qLower, canon) ||
                    queryMatchesTermAtBoundary(qLower, display) ||
                    presetAliases.any { alias -> queryMatchesTermAtBoundary(qLower, alias) }
            }
            .toSet()
        return applyToVideos(
            videos = videos,
            prefs = prefs,
            ignoredHiddenTags = ignoredHidden,
            allowBl = allowBl
        )
    }

    fun applyToHotSearches(
        items: List<HotSearchVideo>,
        knownVideos: Map<Int, VideoCard>,
        prefs: FeedContentPreferences
    ): List<HotSearchVideo> {
        if (items.isEmpty()) return emptyList()
        val visible = items.filterNot { h ->
            if (h.videoId in prefs.dismissedVideoIds) return@filterNot true
            val known = if (h.videoId > 0) knownVideos[h.videoId] else null
            if (known != null && isHidden(known, prefs)) return@filterNot true
            val hasBlSignal = h.rawTags.any { isBlTag(it) } ||
                h.tags.any { isBlTag(it) } ||
                isBlText(title = h.title, rawTitle = h.rawTitle)
            if (prefs.blContentMode == BlContentMode.HIDE && hasBlSignal) return@filterNot true
            matchesHiddenTags(h.rawTags, h.tags, prefs.hiddenTags)
        }
        if (prefs.blContentMode != BlContentMode.SHOW_LESS) return visible
        val (demoted, normal) = visible.partition { h ->
            val known = if (h.videoId > 0) knownVideos[h.videoId] else null
            (known != null && isBlContent(known)) ||
                h.rawTags.any { isBlTag(it) } ||
                h.tags.any { isBlTag(it) } ||
                isBlText(title = h.title, rawTitle = h.rawTitle)
        }
        return if (demoted.isEmpty() || normal.isEmpty()) visible else normal + demoted
    }

    fun applyToRankings(
        items: List<RankItem>,
        prefs: FeedContentPreferences
    ): List<RankItem> {
        if (items.isEmpty()) return emptyList()
        if (prefs.blContentMode == BlContentMode.OFF &&
            prefs.hiddenTags.isEmpty() &&
            prefs.dismissedVideoIds.isEmpty()
        ) {
            return items
        }
        val visible = items.filterNot { item ->
            item.videoId in prefs.dismissedVideoIds ||
                (prefs.blContentMode == BlContentMode.HIDE && isBlContent(item)) ||
                matchesHiddenTags(item.rawTags, item.tags, prefs.hiddenTags)
        }
        if (prefs.blContentMode != BlContentMode.SHOW_LESS) {
            return visible
        }
        val (demoted, normal) = visible.partition { isBlContent(it) }
        return if (demoted.isEmpty() || normal.isEmpty()) visible else normal + demoted
    }

    fun applyToPosts(
        posts: List<PostItem>,
        prefs: FeedContentPreferences,
        knownVideos: Map<Int, VideoCard> = emptyMap(),
        query: String? = null
    ): List<PostItem> {
        if (posts.isEmpty()) return emptyList()
        if (prefs.blContentMode == BlContentMode.OFF &&
            prefs.hiddenTags.isEmpty() &&
            prefs.dismissedVideoIds.isEmpty()
        ) {
            return posts
        }
        val cleanQuery = query?.trim().orEmpty()
        val allowBl = cleanQuery.isNotEmpty() && isBlQuery(cleanQuery)
        val ignoredHidden = if (cleanQuery.isNotEmpty()) {
            val qCanon = canonicalTagKey(cleanQuery)
            val qLower = cleanQuery.removePrefix("#").trim().lowercase(Locale.ROOT)
            prefs.hiddenTags
                .map { canonicalTagKey(it) }
                .filter { canon ->
                    if (canon.isEmpty()) return@filter false
                    if (canon == qCanon) return@filter true
                    val display = displayLabelForCanonicalTag(canon).lowercase(Locale.ROOT)
                    val presetAliases = PRESET_MUTED_TAGS
                        .firstOrNull { canonicalTagKey(it.rawTag) == canon }
                        ?.aliases
                        .orEmpty()
                    queryMatchesTermAtBoundary(qLower, canon) ||
                        queryMatchesTermAtBoundary(qLower, display) ||
                        presetAliases.any { alias -> queryMatchesTermAtBoundary(qLower, alias) }
                }
                .toSet()
        } else {
            emptySet()
        }
        val visible = posts.filterNot { post ->
            if (post.videoId > 0 && post.videoId in prefs.dismissedVideoIds) return@filterNot true
            val linked = if (post.videoId > 0) knownVideos[post.videoId] else null
            if (linked != null && isHidden(linked, prefs, ignoredHiddenTags = ignoredHidden, allowBl = allowBl)) {
                return@filterNot true
            }
            if (!allowBl && prefs.blContentMode == BlContentMode.HIDE && isBlContent(post, knownVideos)) {
                return@filterNot true
            }
            matchesHiddenTags(post.tags, post.tags, prefs.hiddenTags, ignoredHidden)
        }
        if (prefs.blContentMode != BlContentMode.SHOW_LESS || allowBl) {
            return visible
        }
        val (demoted, normal) = visible.partition { isBlContent(it, knownVideos) }
        return if (demoted.isEmpty() || normal.isEmpty()) visible else normal + demoted
    }

    fun applyToTagGroups(
        groups: List<TagGroup>,
        prefs: FeedContentPreferences
    ): List<TagGroup> {
        if (groups.isEmpty()) return emptyList()
        if (prefs.blContentMode != BlContentMode.HIDE && prefs.hiddenTags.isEmpty()) {
            return groups
        }
        return groups.mapNotNull { group ->
            val filtered = group.tags.filterNot { tag -> isTagMuted(tag, prefs) }
            if (filtered.isEmpty()) null else group.copy(tags = filtered)
        }
    }

    fun recordNotInterestedTagWeights(
        existing: Map<String, Double>,
        video: VideoCard
    ): Map<String, Double> {
        val next = LinkedHashMap<String, Double>(existing)
        val candidateTags = (video.rawTags + video.tags)
            .mapNotNull { raw ->
                val lower = raw.trim().lowercase(Locale.ROOT)
                if (lower.isEmpty() || lower in GENERIC_DISLIKE_EXCLUSION_TAGS) return@mapNotNull null
                val canon = canonicalTagKey(raw)
                if (canon.isEmpty() || canon in GENERIC_DISLIKE_EXCLUSION_TAGS) return@mapNotNull null
                val displayLower = displayLabelForCanonicalTag(canon).lowercase(Locale.ROOT)
                if (displayLower in GENERIC_DISLIKE_EXCLUSION_TAGS) return@mapNotNull null
                canon
            }
            .distinct()
        candidateTags.forEach { tag ->
            val prev = next[tag] ?: 0.0
            next[tag] = (prev + 1.5).coerceAtMost(9.0)
        }
        if (next.size <= MAX_DISLIKED_TAGS) return next
        return next.entries
            .sortedByDescending { it.value }
            .take(MAX_DISLIKED_TAGS)
            .associate { it.key to it.value }
    }
}

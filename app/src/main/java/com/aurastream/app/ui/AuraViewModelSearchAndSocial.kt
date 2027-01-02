package com.aurastream.app.ui

import androidx.lifecycle.viewModelScope
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.Author
import com.aurastream.app.data.CommentItem
import com.aurastream.app.data.Detail
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.EpisodeReleaseNotifier
import com.aurastream.app.data.EpisodeReminder
import com.aurastream.app.data.FeedContentFilter
import com.aurastream.app.data.HybridDramaTranslator
import com.aurastream.app.data.PlayInfo
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.StreamQualityMode
import com.aurastream.app.data.SystemHealthChecker
import com.aurastream.app.data.TranslationBatchDelta
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.data.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

internal data class ReminderMetaUpdate(
    val videoId: Int,
    val title: String = "",
    val cover: String = "",
    val episodeCount: Int = 1,
    val isFinished: Boolean = false
)

internal fun sortEpisodeRemindersImpl(items: List<EpisodeReminder>): List<EpisodeReminder> {
    return items
        .distinctBy { it.videoId }
        .sortedWith(
            compareByDescending<EpisodeReminder> { it.hasNewEpisodes }
                .thenByDescending { it.lastNewEpisodeAt }
                .thenByDescending { it.addedAt }
        )
        .take(80)
}

internal fun AuraViewModel.toggleEpisodeReminderImpl(video: VideoCard, detailOverride: Detail? = null) {
    indexVideos(listOf(video))
    val snap = _uiState.value
    val existing = snap.episodeReminders.firstOrNull { it.videoId == video.id }
    if (existing != null) {
        removeEpisodeReminder(video.id)
        return
    }
    val detail = detailOverride ?: snap.detailCache[video.id]
    val known = snap.knownVideos[video.id]
    val hist = snap.history.firstOrNull { it.id == video.id }
    val activeEp = snap.activeEpisodeByVideo[video.id] ?: hist?.ep ?: 1
    val latestKnown = maxOf(
        video.episodeCount,
        video.totalEpisodes,
        detail?.episodeCount ?: 0,
        detail?.totalEpisodes ?: 0,
        detail?.episodes?.size ?: 0,
        known?.episodeCount ?: 0,
        known?.totalEpisodes ?: 0,
        activeEp,
        1
    )
    val isFinished = video.isFinished || (detail?.isFinished == true) || (known?.isFinished == true)
    val bestTitle = sequenceOf(
        video.title,
        detail?.title,
        known?.title,
        hist?.title
    ).filterNotNull().firstOrNull { it.isNotBlank() && !AuraViewModel.isGenericDramaTitle(it) }
        ?: video.title.ifBlank { "Drama #${video.id}" }
    val bestCover = sequenceOf(
        video.cover,
        detail?.cover,
        known?.cover,
        hist?.cover
    ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
    val now = System.currentTimeMillis()
    val reminder = EpisodeReminder(
        videoId = video.id,
        title = bestTitle,
        cover = bestCover,
        lastKnownEpisodeCount = latestKnown,
        latestSeenEpisodeCount = latestKnown,
        isFinished = isFinished,
        addedAt = now,
        lastCheckedAt = now,
        lastNewEpisodeAt = 0L
    )
    _uiState.update { state ->
        state.copy(
            episodeReminders = sortEpisodeRemindersImpl(listOf(reminder) + state.episodeReminders.filterNot { it.videoId == video.id }),
            reminderOptInRequestCount = state.reminderOptInRequestCount + 1
        )
    }
    persistVault()
    scheduleCloudLibrarySync()
    val statusMsg = if (isFinished) {
        "Reminder saved · All $latestKnown episodes available"
    } else {
        "Release reminder on · Alerting after Ep $latestKnown"
    }
    showToast(statusMsg)
}

internal fun AuraViewModel.removeEpisodeReminderImpl(videoId: Int) {
    val existed = _uiState.value.episodeReminders.any { it.videoId == videoId }
    if (!existed) return
    _uiState.update { state ->
        state.copy(episodeReminders = state.episodeReminders.filterNot { it.videoId == videoId })
    }
    persistVault()
    scheduleCloudLibrarySync()
    if (_uiState.value.episodeReminders.none { it.hasNewEpisodes }) {
        EpisodeReleaseNotifier.cancel(repository.appContext)
    }
    showToast("Release reminder removed")
}

internal fun AuraViewModel.clearEpisodeRemindersImpl() {
    if (_uiState.value.episodeReminders.isEmpty()) return
    _uiState.update { it.copy(episodeReminders = emptyList()) }
    persistVault()
    scheduleCloudLibrarySync()
    EpisodeReleaseNotifier.cancel(repository.appContext)
    showToast("Release reminders cleared")
}

internal fun AuraViewModel.markReminderEpisodesSeenImpl(
    videoId: Int,
    upToEpisode: Int? = null,
    silent: Boolean = false
) {
    var didChange = false
    _uiState.update { state ->
        didChange = false
        val existing = state.episodeReminders.firstOrNull { it.videoId == videoId } ?: return@update state
        val requestedCap = upToEpisode ?: existing.lastKnownEpisodeCount
        val targetKnown = maxOf(existing.lastKnownEpisodeCount, existing.latestSeenEpisodeCount, requestedCap, 1)
        val safeMinSeen = existing.latestSeenEpisodeCount.coerceIn(0, targetKnown)
        val targetSeen = requestedCap.coerceIn(safeMinSeen, targetKnown)
        if (targetSeen == existing.latestSeenEpisodeCount && targetKnown == existing.lastKnownEpisodeCount) {
            return@update state
        }
        didChange = true
        val updated = state.episodeReminders.map { rem ->
            if (rem.videoId == videoId) {
                rem.copy(
                    lastKnownEpisodeCount = targetKnown,
                    latestSeenEpisodeCount = targetSeen
                )
            } else {
                rem
            }
        }
        state.copy(episodeReminders = sortEpisodeRemindersImpl(updated))
    }
    if (!didChange) return
    persistVault()
    scheduleCloudLibrarySync()
    if (_uiState.value.episodeReminders.none { it.hasNewEpisodes }) {
        EpisodeReleaseNotifier.cancel(repository.appContext)
    }
    if (!silent) {
        showToast("Marked episodes as seen")
    }
}

internal fun AuraViewModel.markAllReminderEpisodesSeenImpl() {
    val hasAnyNew = _uiState.value.episodeReminders.any { it.hasNewEpisodes }
    if (!hasAnyNew) return
    _uiState.update { state ->
        val updated = state.episodeReminders.map { rem ->
            rem.copy(latestSeenEpisodeCount = rem.lastKnownEpisodeCount)
        }
        state.copy(episodeReminders = sortEpisodeRemindersImpl(updated))
    }
    persistVault()
    scheduleCloudLibrarySync()
    EpisodeReleaseNotifier.cancel(repository.appContext)
    showToast("All release alerts marked seen")
}

internal fun AuraViewModel.setEpisodeReleaseNotificationsEnabledImpl(enabled: Boolean) {
    _uiState.update { state ->
        state.copy(
            episodeReleaseNotificationsEnabled = enabled,
            reminderOptInRequestCount = if (enabled) state.reminderOptInRequestCount + 1 else state.reminderOptInRequestCount
        )
    }
    persistVault()
    if (!enabled) {
        EpisodeReleaseNotifier.cancel(repository.appContext)
    }
    showToast(if (enabled) "Episode release notifications enabled" else "Episode release notifications muted")
}

internal fun AuraViewModel.openRemindedDramaImpl(reminder: EpisodeReminder) {
    val snap = _uiState.value
    val baseCard = snap.knownVideos[reminder.videoId]
        ?: snap.homeCatalog.firstOrNull { it.id == reminder.videoId }
        ?: VideoCard(
            id = reminder.videoId,
            title = reminder.title,
            cover = reminder.cover,
            episodeCount = reminder.lastKnownEpisodeCount.coerceAtLeast(1),
            totalEpisodes = reminder.lastKnownEpisodeCount.coerceAtLeast(1),
            isFinished = reminder.isFinished
        )
    val mergedEpisodes = maxOf(baseCard.episodeCount, reminder.lastKnownEpisodeCount, 1)
    val mergedTotal = maxOf(baseCard.totalEpisodes, mergedEpisodes)
    val card = baseCard.copy(
        title = if (baseCard.title.isNotBlank() && !AuraViewModel.isGenericDramaTitle(baseCard.title)) {
            baseCard.title
        } else {
            reminder.title.ifBlank { baseCard.title }
        },
        cover = baseCard.cover.ifBlank { reminder.cover },
        episodeCount = mergedEpisodes,
        totalEpisodes = mergedTotal,
        isFinished = baseCard.isFinished || reminder.isFinished
    )
    val targetEp = if (reminder.hasNewEpisodes) {
        (reminder.latestSeenEpisodeCount + 1).coerceIn(1, mergedEpisodes)
    } else {
        getActiveEpisode(reminder.videoId).coerceIn(1, mergedEpisodes)
    }
    markReminderEpisodesSeen(reminder.videoId, upToEpisode = reminder.lastKnownEpisodeCount, silent = true)
    val feedContext = if (snap.homeCatalog.any { it.id == card.id }) {
        snap.homeCatalog.map { if (it.id == card.id) card else it }
    } else {
        listOf(card) + snap.homeCatalog
    }
    openDramaInFeed(card, feedContext, targetEp)
}

internal fun AuraViewModel.openRemindedDramaByIdImpl(videoId: Int) {
    if (videoId <= 0) return
    val snap = _uiState.value
    val reminder = snap.episodeReminders.firstOrNull { it.videoId == videoId }
    if (reminder != null) {
        openRemindedDrama(reminder)
        return
    }
    val fallback = snap.knownVideos[videoId]
        ?: buildKnownAndOfflinePool(snap).firstOrNull { it.id == videoId }
        ?: VideoCard(id = videoId, title = "Short Drama", cover = "")
    val targetEp = getActiveEpisode(videoId)
    ensureVideoDetailLoaded(videoId, targetEp)
    openDramaInFeed(fallback, listOf(fallback) + snap.homeCatalog, targetEp)
}

internal fun AuraViewModel.reconcileRemindersWithUpdatesImpl(
    updates: List<ReminderMetaUpdate>,
    notifyIfNew: Boolean
): List<EpisodeReminder> {
    if (updates.isEmpty()) return emptyList()
    val updateById = updates.associateBy { it.videoId }
    val now = System.currentTimeMillis()
    var changed = false
    val newlyReleased = mutableListOf<EpisodeReminder>()
    _uiState.update { state ->
        changed = false
        newlyReleased.clear()
        if (state.episodeReminders.isEmpty()) return@update state
        val updatedList = state.episodeReminders.map { rem ->
            val incoming = updateById[rem.videoId] ?: return@map rem
            val incomingCount = incoming.episodeCount.coerceAtLeast(1)
            val nextKnown = maxOf(rem.lastKnownEpisodeCount, incomingCount)
            val nextTitle = if (incoming.title.isNotBlank() && !AuraViewModel.isGenericDramaTitle(incoming.title)) {
                incoming.title
            } else {
                rem.title
            }
            val nextCover = incoming.cover.ifBlank { rem.cover }
            val nextFinished = rem.isFinished || incoming.isFinished
            val discoveredNewEps = nextKnown > rem.lastKnownEpisodeCount
            val nextLastNewAt = if (discoveredNewEps) now else rem.lastNewEpisodeAt
            val nextRem = rem.copy(
                title = nextTitle,
                cover = nextCover,
                lastKnownEpisodeCount = nextKnown,
                isFinished = nextFinished,
                lastCheckedAt = now,
                lastNewEpisodeAt = nextLastNewAt
            )
            if (nextRem != rem) {
                changed = true
            }
            if (discoveredNewEps && nextRem.hasNewEpisodes) {
                newlyReleased.add(nextRem)
            }
            nextRem
        }
        if (!changed) state else state.copy(episodeReminders = sortEpisodeRemindersImpl(updatedList))
    }
    if (changed) {
        persistVault()
        scheduleCloudLibrarySyncImpl()
    }
    if (notifyIfNew && newlyReleased.isNotEmpty() && _uiState.value.episodeReleaseNotificationsEnabled) {
        val allWithNew = _uiState.value.episodeReminders.filter { it.hasNewEpisodes }
        EpisodeReleaseNotifier.notifyNewEpisodes(repository.appContext, allWithNew)
    }
    return newlyReleased
}

internal fun AuraViewModel.checkEpisodeRemindersImpl(manual: Boolean = false) {
    val snap = _uiState.value
    val currentReminders = snap.episodeReminders
    if (currentReminders.isEmpty()) {
        if (manual) showToast("No episode reminders set yet")
        return
    }
    if (snap.offlineOnlyMode) {
        if (manual) showToast("Offline-Only Mode is active · Turn it off in Downloads to check online")
        return
    }
    if (!repository.isNetworkAvailable()) {
        if (manual) showToast("Offline · Connect to check new episodes")
        return
    }
    val now = monotonicClockMs()
    if (!manual && lastAutoReminderCheckMs > 0L && now - lastAutoReminderCheckMs < 10L * 60_000L) {
        return
    }
    if (episodeReminderCheckJob?.isActive == true) {
        return
    }
    lastAutoReminderCheckMs = now
    val candidates = currentReminders.filter { !it.isFinished || manual }.take(20)
    if (candidates.isEmpty()) {
        if (manual) showToast("All reminded dramas are already completed")
        return
    }
    val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
        val currentJob = currentCoroutineContext()[Job]
        _uiState.update { it.copy(isCheckingEpisodeReminders = true) }
        try {
            val semaphore = Semaphore(3)
            val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
            val fetchedDetails = coroutineScope {
                candidates.map { rem ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val detail = runSuspendCatching {
                                api.fetchDetail(rem.videoId, forceRefresh = manual)
                            }.getOrNull()
                            rem.videoId to detail
                        }
                    }
                }.mapNotNull { deferred ->
                    val (vid, detail) = deferred.await()
                    if (detail != null) vid to detail else null
                }
            }
            val checkedAt = System.currentTimeMillis()
            if (fetchedDetails.isNotEmpty()) {
                _uiState.update { state ->
                    var nextDetails = state.detailCache
                    var nextKnown = state.knownVideos
                    fetchedDetails.forEach { (vid, detail) ->
                        nextDetails = boundedMapPut(nextDetails, vid, detail, maxEntries)
                        val existing = nextKnown[vid]
                        val resolvedEps = maxOf(existing?.episodeCount ?: 0, detail.episodeCount, detail.episodes.size, 1)
                        val resolvedTotal = maxOf(existing?.totalEpisodes ?: 0, detail.totalEpisodes, resolvedEps)
                        val cleanDetailTitle = detail.title.takeIf { it.isNotBlank() && !AuraViewModel.isGenericDramaTitle(it) }
                        val updatedCard = if (existing != null) {
                            existing.copy(
                                title = cleanDetailTitle ?: existing.title,
                                cover = detail.cover.ifBlank { existing.cover },
                                episodeCount = resolvedEps,
                                totalEpisodes = resolvedTotal,
                                isFinished = existing.isFinished || detail.isFinished
                            )
                        } else {
                            VideoCard(
                                id = vid,
                                title = cleanDetailTitle ?: detail.title.ifBlank { "Drama #$vid" },
                                cover = detail.cover,
                                episodeCount = resolvedEps,
                                totalEpisodes = resolvedTotal,
                                isFinished = detail.isFinished
                            )
                        }
                        nextKnown = boundedMapPut(nextKnown, vid, updatedCard, maxEntries)
                    }
                    state.copy(
                        detailCache = nextDetails,
                        knownVideos = nextKnown,
                        lastEpisodeReminderCheckAt = checkedAt
                    )
                }
                val updates = fetchedDetails.map { (vid, detail) ->
                    ReminderMetaUpdate(
                        videoId = vid,
                        title = detail.title,
                        cover = detail.cover,
                        episodeCount = maxOf(detail.episodeCount, detail.totalEpisodes, detail.episodes.size, 1),
                        isFinished = detail.isFinished
                    )
                }
                val newlyReleased = reconcileRemindersWithUpdates(updates, notifyIfNew = true)
                if (manual) {
                    val totalNewEps = newlyReleased.sumOf { it.newEpisodeCount }
                    if (totalNewEps > 0) {
                        showToast(
                            if (totalNewEps == 1) "1 new episode released"
                            else "$totalNewEps new episodes released"
                        )
                    } else {
                        val existingUnseen = _uiState.value.episodeReminders.sumOf { it.newEpisodeCount }
                        if (existingUnseen > 0) {
                            showToast("$existingUnseen unseen ${if (existingUnseen == 1) "episode" else "episodes"} waiting")
                        } else {
                            showToast("All reminded dramas are up to date")
                        }
                    }
                }
            } else {
                if (!manual) {
                    lastAutoReminderCheckMs = 0L
                }
                _uiState.update { it.copy(lastEpisodeReminderCheckAt = checkedAt) }
                if (manual) {
                    showToast("Could not reach server · Try again shortly")
                }
            }
        } finally {
            if (episodeReminderCheckJob === currentJob) {
                _uiState.update { it.copy(isCheckingEpisodeReminders = false) }
            }
        }
    }
    episodeReminderCheckJob = job
    job.start()
}

internal fun buildKnownAndOfflinePoolImpl(state: AuraUiState): List<VideoCard> {
    val historyCards = state.history.map { prog ->
        VideoCard(
            id = prog.id,
            title = prog.title,
            cover = prog.cover,
            tags = prog.tags,
            episodeCount = prog.episodeCount.coerceAtLeast(prog.ep),
            totalEpisodes = prog.episodeCount.coerceAtLeast(prog.ep),
            isFinished = prog.isFinished
        )
    }
    val rankingCards = state.rankingItems.map { rank ->
        VideoCard(
            id = rank.videoId,
            title = rank.title,
            cover = rank.cover,
            score = rank.score,
            hot = rank.playCount,
            tags = rank.tags,
            episodeCount = rank.episodeCount,
            totalEpisodes = rank.episodeCount,
            isFinished = rank.isFinished,
            rawTitle = rank.rawTitle,
            rawTags = rank.rawTags
        )
    }
    val offlineCards = state.offlineEpisodes.groupBy { it.videoId }.mapNotNull { (vid, eps) ->
        val first = eps.firstOrNull() ?: return@mapNotNull null
        val maxEp = eps.maxOf { it.epNum }.coerceAtLeast(1)
        VideoCard(
            id = vid,
            title = first.title,
            cover = first.cover,
            episodeCount = maxOf(state.detailCache[vid]?.episodeCount ?: 0, maxEp),
            totalEpisodes = maxOf(state.detailCache[vid]?.totalEpisodes ?: 0, maxEp)
        )
    }
    return (state.knownVideos.values + state.homeCatalog + state.shortDramas + state.animeDramas + rankingCards + historyCards + offlineCards)
        .distinctBy { it.id }
}

internal fun AuraViewModel.loadCreatorContentImpl(author: Author, pullRefresh: Boolean = false) {
    val key = creatorKey(author)
    val cleanName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(author.name)
    val resolvedId = resolveAuthorId(author)
    val snap = _uiState.value
    val pool = buildKnownAndOfflinePool(snap)

    fun matchesAuthor(candidateAuthor: Author, detailAuthor: Author? = null): Boolean {
        if (author.id > 0 && (candidateAuthor.id == author.id || detailAuthor?.id == author.id)) {
            return true
        }
        if (resolveAuthorId(candidateAuthor) == resolvedId) return true
        if (detailAuthor != null && resolveAuthorId(detailAuthor) == resolvedId) return true
        return candidateAuthor.name.equals(cleanName, ignoreCase = true) ||
            detailAuthor?.name?.equals(cleanName, ignoreCase = true) == true
    }

    val matchedPostsLocal = FeedContentFilter.applyToPosts(
        posts = snap.communityPosts.filter { post -> matchesAuthor(post.author) },
        prefs = currentFeedPrefs(snap),
        knownVideos = snap.knownVideos
    )
    val postLinkedVideos = matchedPostsLocal.mapNotNull { post ->
        if (post.videoId > 0) pool.firstOrNull { it.id == post.videoId } else null
    }

    val matchedVideosLocal = FeedContentFilter.applyToVideos(
        videos = (pool.filter { card ->
            matchesAuthor(card.author, snap.detailCache[card.id]?.author)
        } + postLinkedVideos).distinctBy { it.id },
        prefs = currentFeedPrefs(snap)
    )

    val online = isOnlineRequestsAllowed(snap)
    creatorLoadJob?.cancel()
    _uiState.update { state ->
        state.copy(
            creatorVideos = state.creatorVideos + (key to matchedVideosLocal),
            creatorPosts = state.creatorPosts + (key to matchedPostsLocal),
            isLoadingCreator = online && !pullRefresh,
            isRefreshingSubScreen = pullRefresh && online
        )
    }

    if (!online) return

    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val currentJob = coroutineContext[Job]
        try {
            val remoteVideosDeferred = async { runSuspendCatching { api.searchVideos(cleanName) }.getOrDefault(emptyList()) }
            val remotePostsDeferred = async { runSuspendCatching { api.searchPosts(cleanName) }.getOrDefault(emptyList()) }
            val remoteVideos = remoteVideosDeferred.await()
            val remotePosts = remotePostsDeferred.await()
            val matchingRemoteVideos = remoteVideos.filter { card ->
                matchesAuthor(card.author)
            }
            val matchingRemotePosts = remotePosts.filter { post ->
                matchesAuthor(post.author)
            }
            if (matchingRemoteVideos.isNotEmpty()) {
                indexVideos(matchingRemoteVideos)
            }
            _uiState.update { cur ->
                val curPool = buildKnownAndOfflinePool(cur)
                val prefsNow = currentFeedPrefs(cur)
                val mergedPosts = FeedContentFilter.applyToPosts(
                    posts = (matchedPostsLocal + matchingRemotePosts).distinctBy { it.id },
                    prefs = prefsNow,
                    knownVideos = cur.knownVideos
                )
                val linkedFromPosts = mergedPosts.mapNotNull { post ->
                    if (post.videoId > 0) curPool.firstOrNull { it.id == post.videoId } else null
                }
                val finalVideos = FeedContentFilter.applyToVideos(
                    videos = (matchedVideosLocal + matchingRemoteVideos + linkedFromPosts).distinctBy { it.id },
                    prefs = prefsNow
                )
                cur.copy(
                    creatorVideos = cur.creatorVideos + (key to finalVideos),
                    creatorPosts = cur.creatorPosts + (key to mergedPosts),
                    isLoadingCreator = false,
                    isRefreshingSubScreen = false
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        } finally {
            if (creatorLoadJob === currentJob) {
                _uiState.update { it.copy(isLoadingCreator = false, isRefreshingSubScreen = false) }
            }
        }
    }
    creatorLoadJob = job
    job.start()
}

internal fun AuraViewModel.toggleFollowAuthorImpl(authorId: Int, authorName: String) {
    val safeId = if (authorId > 0) authorId else resolveAuthorId(Author(id = 0, name = authorName))
    _uiState.update { state ->
        val exists = state.follows.contains(safeId)
        val next = if (exists) state.follows - safeId else state.follows + safeId
        state.copy(follows = next)
    }
    persistVault()
    scheduleCloudLibrarySync()
    showToast(
        if (_uiState.value.follows.contains(safeId)) "Following $authorName"
        else "Unfollowed $authorName"
    )
}

internal fun AuraViewModel.postCommentImpl(videoId: Int, text: String) {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return
    val nick = _uiState.value.userProfile?.nickname ?: "Viewer"
    val existing = _uiState.value.commentsByVideo[videoId].orEmpty()
    val existingIds = existing.map { it.id }.toSet()
    var localId = -((System.currentTimeMillis() % 900_000L).toInt() + 1)
    while (localId in existingIds) {
        localId--
    }
    val newComment = CommentItem(
        id = localId,
        userId = _uiState.value.userProfile?.id ?: 0,
        nickname = nick,
        avatarColor = "#0068E6",
        text = trimmed,
        time = "Just now",
        likeCount = 0,
        liked = false,
        replyCount = 0,
        isPinned = false,
        ipRegion = ""
    )
    _uiState.update { state ->
        val current = state.commentsByVideo[videoId].orEmpty()
        state.copy(
            commentsByVideo = state.commentsByVideo + (videoId to (listOf(newComment) + current))
        )
    }
    showToast("Comment posted")
}

internal fun AuraViewModel.toggleCommentLikeImpl(videoId: Int, commentId: Int) {
    _uiState.update { state ->
        val list = state.commentsByVideo[videoId].orEmpty().map { c ->
            if (c.id == commentId) {
                val liked = !c.liked
                c.copy(
                    liked = liked,
                    likeCount = (c.likeCount + if (liked) 1 else -1).coerceAtLeast(0)
                )
            } else c
        }
        state.copy(commentsByVideo = state.commentsByVideo + (videoId to list))
    }
}

internal fun AuraViewModel.filterLocalPoolForQueryImpl(state: AuraUiState, query: String): List<VideoCard> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    val reverseTerms = DramaTranslator.reverseSearchKeywords(trimmed)
    val matched = buildKnownAndOfflinePool(state).filter { card ->
        val detailAuthorName = state.detailCache[card.id]?.author?.name.orEmpty()
        card.title.contains(trimmed, ignoreCase = true) ||
            card.author.name.contains(trimmed, ignoreCase = true) ||
            detailAuthorName.contains(trimmed, ignoreCase = true) ||
            card.tags.any { tag -> tag.contains(trimmed, ignoreCase = true) } ||
            card.rawTags.any { tag -> tag.contains(trimmed, ignoreCase = true) } ||
            card.description.contains(trimmed, ignoreCase = true) ||
            reverseTerms.any { cn ->
                card.title.contains(cn, ignoreCase = true) ||
                    card.author.name.contains(cn, ignoreCase = true) ||
                    card.tags.any { t -> t.contains(cn, ignoreCase = true) } ||
                    card.rawTags.any { t -> t.contains(cn, ignoreCase = true) }
            }
    }
    return FeedContentFilter.applyToSearchResults(matched, trimmed, currentFeedPrefs(state))
}

internal fun AuraViewModel.filterLocalPostsForQueryImpl(state: AuraUiState, trimmed: String): List<PostItem> {
    if (trimmed.isEmpty()) return emptyList()
    val reverseTerms = DramaTranslator.reverseSearchKeywords(trimmed)
    val matched = state.communityPosts.filter { post ->
        post.title.contains(trimmed, ignoreCase = true) ||
            post.desc.contains(trimmed, ignoreCase = true) ||
            post.content.contains(trimmed, ignoreCase = true) ||
            post.author.name.contains(trimmed, ignoreCase = true) ||
            post.tags.any { tag -> tag.contains(trimmed, ignoreCase = true) } ||
            reverseTerms.any { cn ->
                post.title.contains(cn, ignoreCase = true) ||
                    post.desc.contains(cn, ignoreCase = true) ||
                    post.tags.any { t -> t.contains(cn, ignoreCase = true) }
            }
    }
    return FeedContentFilter.applyToPosts(matched, currentFeedPrefs(state), state.knownVideos, query = trimmed)
}

internal suspend fun AuraViewModel.executeUpstreamSearchImpl(
    cleaned: String,
    page: Int = 1
): Pair<List<VideoCard>, List<PostItem>> = coroutineScope {
    val videoDeferred = async { api.searchVideos(cleaned, page = page) }
    val postDeferred = async { api.searchPosts(cleaned, page = page) }
    var videoResults = videoDeferred.await()
    var postResults = postDeferred.await()

    val cnTerms = DramaTranslator.reverseSearchKeywords(cleaned)
    if (postResults.isEmpty() && cnTerms.isNotEmpty()) {
        for (cn in cnTerms) {
            val extraPosts = api.searchPosts(cn, page = page)
            if (extraPosts.isNotEmpty()) {
                postResults = extraPosts
                break
            }
        }
    }

    if (videoResults.isNotEmpty()) {
        return@coroutineScope videoResults to postResults
    }
    val stateSnap = _uiState.value
    val activePrefs = currentFeedPrefs(stateSnap)
    val visibleTags = if (FeedContentFilter.isBlQuery(cleaned)) {
        stateSnap.tagGroups.flatMap { it.tags }
    } else {
        FeedContentFilter.applyToTagGroups(stateSnap.tagGroups, activePrefs).flatMap { it.tags }
    }
    val matchingTag = visibleTags.firstOrNull {
        it.name.equals(cleaned, ignoreCase = true) ||
            it.slug.equals(cleaned, ignoreCase = true) ||
            it.rawName.equals(cleaned, ignoreCase = true)
    } ?: visibleTags.firstOrNull {
        it.name.contains(cleaned, ignoreCase = true)
    }
    val tagVideos = if (matchingTag != null) {
        api.fetchTagVideos(
            tagSlug = matchingTag.slug,
            page = page,
            tagName = matchingTag.name,
            tagId = matchingTag.id,
            rawTagName = matchingTag.rawName
        )
    } else {
        emptyList()
    }
    if (FeedContentFilter.applyToSearchResults(tagVideos, cleaned, activePrefs).isNotEmpty()) {
        return@coroutineScope tagVideos to postResults
    }
    for (cn in cnTerms) {
        val extraVideos = api.searchVideos(cn, page = page)
        if (extraVideos.isNotEmpty()) {
            videoResults = extraVideos
            break
        }
    }
    if (videoResults.isEmpty()) {
        val aiExpandedTerms = HybridDramaTranslator.expandEnglishSearchToChineseKeywords(cleaned, limit = 3)
            .filterNot { it in cnTerms }
        for (aiCn in aiExpandedTerms) {
            val aiVideos = api.searchVideos(aiCn, page = page)
            if (aiVideos.isNotEmpty()) {
                videoResults = aiVideos
                break
            }
        }
        if (postResults.isEmpty()) {
            for (aiCn in aiExpandedTerms) {
                val aiPosts = api.searchPosts(aiCn, page = page)
                if (aiPosts.isNotEmpty()) {
                    postResults = aiPosts
                    break
                }
            }
        }
    }
    videoResults to postResults
}

internal fun AuraViewModel.updateSearchQueryImpl(query: String) {
    searchJob?.cancel()
    searchLoadMoreJob?.cancel()
    searchPostLoadMoreJob?.cancel()
    val trimmed = query.trim()
    if (trimmed.isEmpty()) {
        _uiState.update {
            it.copy(
                searchQuery = query,
                searchResults = emptyList(),
                searchPostResults = emptyList(),
                isSearching = false,
                searchVideoPage = 1,
                hasMoreSearchVideos = false,
                isLoadingMoreSearchVideos = false,
                searchPostPage = 1,
                hasMoreSearchPosts = false,
                isLoadingMoreSearchPosts = false
            )
        }
        return
    }
    val online = isOnlineRequestsAllowed()
    val snap = _uiState.value
    val localPool = if (!online) filterLocalPoolForQueryImpl(snap, trimmed) else emptyList()
    val localPosts = if (!online) filterLocalPostsForQueryImpl(snap, trimmed) else emptyList()
    _uiState.update {
        it.copy(
            searchQuery = query,
            searchResults = localPool,
            searchPostResults = localPosts,
            isSearching = online,
            searchVideoPage = 1,
            hasMoreSearchVideos = online,
            isLoadingMoreSearchVideos = false,
            searchPostPage = 1,
            hasMoreSearchPosts = online,
            isLoadingMoreSearchPosts = false
        )
    }
    if (!online) return
    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val currentJob = coroutineContext[Job]
        try {
            delay(260)
            val (videoResults, postResults) = executeUpstreamSearchImpl(trimmed, page = 1)
            indexVideos(videoResults)
            _uiState.update { cur ->
                if (cur.searchQuery.trim() != trimmed) return@update cur
                val refreshedLocal = filterLocalPoolForQueryImpl(cur, trimmed)
                val refreshedLocalPosts = filterLocalPostsForQueryImpl(cur, trimmed)
                val filteredRemote = FeedContentFilter.applyToSearchResults(
                    videoResults.distinctBy { it.id },
                    trimmed,
                    currentFeedPrefs(cur)
                )
                val mergedVideos = if (filteredRemote.isNotEmpty()) {
                    filteredRemote
                } else {
                    refreshedLocal.distinctBy { it.id }
                }
                val filteredRemotePosts = FeedContentFilter.applyToPosts(
                    postResults.distinctBy { it.id },
                    currentFeedPrefs(cur),
                    cur.knownVideos,
                    query = trimmed
                )
                val mergedPosts = if (filteredRemotePosts.isNotEmpty()) {
                    filteredRemotePosts
                } else {
                    refreshedLocalPosts.distinctBy { it.id }
                }
                cur.copy(
                    searchResults = mergedVideos,
                    searchPostResults = mergedPosts,
                    isSearching = false,
                    searchVideoPage = 1,
                    hasMoreSearchVideos = videoResults.size >= 10,
                    searchPostPage = 1,
                    hasMoreSearchPosts = postResults.size >= 10
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        } finally {
            if (searchJob === currentJob) {
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() == trimmed) cur.copy(isSearching = false) else cur
                }
            }
        }
    }
    searchJob = job
    job.start()
}

internal fun AuraViewModel.submitSearchImpl(query: String = _uiState.value.searchQuery, forceRefresh: Boolean = false) {
    val cleaned = query.trim()
    if (cleaned.isEmpty()) return
    AuraAdsManager.onBrowseActionTriggered()
    searchJob?.cancel()
    searchLoadMoreJob?.cancel()
    searchPostLoadMoreJob?.cancel()
    val online = isOnlineRequestsAllowed()
    val snap = _uiState.value
    val localPool = if (!online) filterLocalPoolForQueryImpl(snap, cleaned) else emptyList()
    val localPosts = if (!online) filterLocalPostsForQueryImpl(snap, cleaned) else emptyList()
    _uiState.update { state ->
        val updatedHist = (listOf(cleaned) + state.searchHist.filterNot { it.equals(cleaned, ignoreCase = true) }).take(20)
        state.copy(
            searchQuery = cleaned,
            searchHist = updatedHist,
            searchResults = if (forceRefresh && state.searchResults.isNotEmpty()) state.searchResults else localPool,
            searchPostResults = if (forceRefresh && state.searchPostResults.isNotEmpty()) state.searchPostResults else localPosts,
            isSearching = online,
            searchVideoPage = 1,
            hasMoreSearchVideos = online,
            isLoadingMoreSearchVideos = false,
            searchPostPage = 1,
            hasMoreSearchPosts = online,
            isLoadingMoreSearchPosts = false
        )
    }
    persistVault()
    if (!online) return
    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val currentJob = coroutineContext[Job]
        try {
            val (videoResults, postResults) = executeUpstreamSearchImpl(cleaned, page = 1)
            indexVideos(videoResults)
            _uiState.update { cur ->
                if (cur.searchQuery.trim() != cleaned) return@update cur
                val refreshedLocal = filterLocalPoolForQueryImpl(cur, cleaned)
                val refreshedLocalPosts = filterLocalPostsForQueryImpl(cur, cleaned)
                val filteredRemote = FeedContentFilter.applyToSearchResults(
                    videoResults.distinctBy { it.id },
                    cleaned,
                    currentFeedPrefs(cur)
                )
                val mergedVideos = if (filteredRemote.isNotEmpty()) {
                    filteredRemote
                } else {
                    refreshedLocal.distinctBy { it.id }
                }
                val filteredRemotePosts = FeedContentFilter.applyToPosts(
                    postResults.distinctBy { it.id },
                    currentFeedPrefs(cur),
                    cur.knownVideos,
                    query = cleaned
                )
                val mergedPosts = if (filteredRemotePosts.isNotEmpty()) {
                    filteredRemotePosts
                } else {
                    refreshedLocalPosts.distinctBy { it.id }
                }
                cur.copy(
                    searchResults = mergedVideos,
                    searchPostResults = mergedPosts,
                    isSearching = false,
                    searchVideoPage = 1,
                    hasMoreSearchVideos = videoResults.size >= 10,
                    searchPostPage = 1,
                    hasMoreSearchPosts = postResults.size >= 10
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        } finally {
            if (searchJob === currentJob) {
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() == cleaned) cur.copy(isSearching = false) else cur
                }
            }
        }
    }
    searchJob = job
    job.start()
}

internal fun AuraViewModel.loadMoreSearchVideosImpl() {
    val state = _uiState.value
    val q = state.searchQuery.trim()
    if (q.isEmpty() || state.isSearching || state.isLoadingMoreSearchVideos || !state.hasMoreSearchVideos || !isOnlineRequestsAllowed(state)) {
        return
    }
    val nextPage = state.searchVideoPage + 1
    searchLoadMoreJob?.cancel()
    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val currentJob = coroutineContext[Job]
        _uiState.update { it.copy(isLoadingMoreSearchVideos = true) }
        try {
            val (videoResults, _) = executeUpstreamSearchImpl(q, page = nextPage)
            indexVideos(videoResults)
            _uiState.update { cur ->
                if (cur.searchQuery.trim() != q) {
                    cur.copy(isLoadingMoreSearchVideos = false)
                } else {
                    val existingIds = cur.searchResults.map { it.id }.toSet()
                    val filteredMore = FeedContentFilter.applyToSearchResults(
                        videoResults,
                        q,
                        currentFeedPrefs(cur)
                    )
                    val fresh = filteredMore.filterNot { existingIds.contains(it.id) }
                    cur.copy(
                        searchResults = (cur.searchResults + fresh).distinctBy { it.id },
                        searchVideoPage = if (videoResults.isNotEmpty()) nextPage else cur.searchVideoPage,
                        hasMoreSearchVideos = videoResults.size >= 8,
                        isLoadingMoreSearchVideos = false
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            showToast("Could not load more search results.")
        } finally {
            if (searchLoadMoreJob === currentJob) {
                _uiState.update { it.copy(isLoadingMoreSearchVideos = false) }
            }
        }
    }
    searchLoadMoreJob = job
    job.start()
}

internal fun AuraViewModel.loadMoreSearchPostsImpl() {
    val state = _uiState.value
    val q = state.searchQuery.trim()
    if (q.isEmpty() || state.isSearching || state.isLoadingMoreSearchPosts || !state.hasMoreSearchPosts || !isOnlineRequestsAllowed(state)) {
        return
    }
    val nextPage = state.searchPostPage + 1
    searchPostLoadMoreJob?.cancel()
    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val currentJob = coroutineContext[Job]
        _uiState.update { it.copy(isLoadingMoreSearchPosts = true) }
        try {
            val (_, postResults) = executeUpstreamSearchImpl(q, page = nextPage)
            _uiState.update { cur ->
                if (cur.searchQuery.trim() != q) {
                    cur.copy(isLoadingMoreSearchPosts = false)
                } else {
                    val existingIds = cur.searchPostResults.map { it.id }.toSet()
                    val filteredMorePosts = FeedContentFilter.applyToPosts(
                        postResults,
                        currentFeedPrefs(cur),
                        cur.knownVideos,
                        query = q
                    )
                    val fresh = filteredMorePosts.filterNot { existingIds.contains(it.id) }
                    cur.copy(
                        searchPostResults = (cur.searchPostResults + fresh).distinctBy { it.id },
                        searchPostPage = if (postResults.isNotEmpty()) nextPage else cur.searchPostPage,
                        hasMoreSearchPosts = postResults.size >= 8,
                        isLoadingMoreSearchPosts = false
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            showToast("Could not load more posts.")
        } finally {
            if (searchPostLoadMoreJob === currentJob) {
                _uiState.update { it.copy(isLoadingMoreSearchPosts = false) }
            }
        }
    }
    searchPostLoadMoreJob = job
    job.start()
}

internal fun AuraViewModel.resolveFollowedCreatorsImpl(state: AuraUiState = _uiState.value): List<Author> {
    if (state.follows.isEmpty()) return emptyList()
    val byId = LinkedHashMap<Int, Author>()
    val candidates = buildList {
        state.detailCache.values.forEach { add(it.author) }
        state.communityPosts.forEach { add(it.author) }
        state.searchPostResults.forEach { add(it.author) }
        state.knownVideos.values.forEach { add(it.author) }
        state.homeCatalog.forEach { add(it.author) }
        state.shortDramas.forEach { add(it.author) }
        state.animeDramas.forEach { add(it.author) }
    }
    candidates.forEach { author ->
        if (author.name.isNotBlank() || author.id > 0) {
            val resolvedId = resolveAuthorId(author)
            if (state.follows.contains(resolvedId)) {
                val existing = byId[resolvedId]
                val rawDisplayName = author.name.ifBlank { existing?.name ?: "Creator #$resolvedId" }
                val displayName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(rawDisplayName)
                val avatar = author.avatar.ifBlank { existing?.avatar.orEmpty() }
                val followers = maxOf(author.followers, existing?.followers ?: 0)
                byId[resolvedId] = Author(
                    id = resolvedId,
                    name = displayName,
                    avatar = avatar,
                    followers = followers,
                    isFollowing = true
                )
            }
        }
    }
    state.follows.forEach { followId ->
        if (!byId.containsKey(followId)) {
            byId[followId] = Author(
                id = followId,
                name = if (followId == resolveAuthorId(Author(0, "AuraStream Studio"))) {
                    "AuraStream Studio"
                } else {
                    "Creator Studio"
                },
                isFollowing = true
            )
        }
    }
    return byId.values.toList()
}

internal fun AuraViewModel.setRankingTypeImpl(type: String) {
    val snap = _uiState.value
    val switching = snap.rankingType != type
    if (switching) {
        AuraAdsManager.onBrowseActionTriggered()
    }
    rankingJob?.cancel()
    if (!isOnlineRequestsAllowed(snap)) {
        _uiState.update { cur ->
            cur.copy(
                rankingType = type,
                isLoadingRankings = false,
                rankingItems = if (switching) emptyList() else cur.rankingItems
            )
        }
        return
    }
    _uiState.update { cur ->
        cur.copy(
            rankingType = type,
            isLoadingRankings = true,
            rankingItems = if (switching) emptyList() else cur.rankingItems
        )
    }
    val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
        val currentJob = currentCoroutineContext()[Job]
        try {
            val items = FeedContentFilter.applyToRankings(api.fetchRankings(type), currentFeedPrefs())
            _uiState.update { cur ->
                if (cur.rankingType != type) return@update cur
                if (items.isNotEmpty() || switching) {
                    cur.copy(rankingItems = items, isLoadingRankings = false)
                } else {
                    cur.copy(isLoadingRankings = false)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            _uiState.update { cur ->
                if (cur.rankingType == type) cur.copy(isLoadingRankings = false) else cur
            }
        } finally {
            if (rankingJob === currentJob) {
                _uiState.update { cur ->
                    if (cur.rankingType == type) cur.copy(isLoadingRankings = false) else cur
                }
            }
        }
    }
    rankingJob = job
    job.start()
}

internal fun AuraViewModel.runSystemHealthDiagnosticsImpl() {
    val appCtx = repository.appContext ?: return
    if (_uiState.value.isRunningSystemHealthCheck) return
    val isOfflineOnly = _uiState.value.offlineOnlyMode
    systemHealthJob?.cancel()
    val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
        val currentJob = currentCoroutineContext()[Job]
        _uiState.update { it.copy(isRunningSystemHealthCheck = true) }
        try {
            val report = SystemHealthChecker.runDiagnostics(appCtx, offlineOnlyMode = isOfflineOnly)
            if (systemHealthJob === currentJob) {
                _uiState.update { it.copy(systemHealthReport = report, isRunningSystemHealthCheck = false) }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val safeMsg = com.aurastream.app.data.AuraSecurityGuard.maskSecretDomains(t.message)
                .take(60)
                .ifBlank { "unknown error" }
            showToast("Health check failed: $safeMsg")
        } finally {
            if (systemHealthJob === currentJob) {
                _uiState.update { it.copy(isRunningSystemHealthCheck = false) }
                systemHealthJob = null
            }
        }
    }
    systemHealthJob = job
    job.start()
}

internal fun AuraViewModel.applyTranslationDeltaImpl(delta: TranslationBatchDelta) {
    if (delta.fallbackToTranslated.isEmpty() && delta.rawToTranslated.isEmpty()) return
    fun resolveText(current: String): String {
        if (current.isBlank()) return current
        delta.fallbackToTranslated[current]?.let { return it }
        delta.rawToTranslated[current]?.let { return it }
        return current
    }
    fun resolveField(rawKey: String, current: String): String {
        if (rawKey.isNotBlank()) {
            delta.rawToTranslated[rawKey]?.let { return it }
        }
        return resolveText(current)
    }
    fun patchCard(card: VideoCard): VideoCard {
        val newTitle = resolveField(card.rawTitle, card.title)
        val newDesc = resolveField(card.rawDescription, card.description)
        val newAuthorName = resolveText(card.author.name)
        var tagsChanged = false
        val newTags = card.tags.map { tag ->
            val mapped = resolveText(tag)
            if (mapped != tag) tagsChanged = true
            mapped
        }
        if (newTitle == card.title && newDesc == card.description && newAuthorName == card.author.name && !tagsChanged) {
            return card
        }
        return card.copy(
            title = newTitle,
            description = newDesc,
            tags = if (tagsChanged) newTags else card.tags,
            author = if (newAuthorName != card.author.name) card.author.copy(name = newAuthorName) else card.author
        )
    }
    fun patchDetail(detail: Detail): Detail {
        val newTitle = resolveField(detail.rawTitle, detail.title)
        val newDesc = resolveField(detail.rawDescription, detail.description)
        val newAuthorName = resolveText(detail.author.name)
        var tagsChanged = false
        val newTags = detail.tags.map { tag ->
            val mapped = resolveText(tag)
            if (mapped != tag) tagsChanged = true
            mapped
        }
        var episodesChanged = false
        val newEpisodes = detail.episodes.map { ep ->
            val mappedTitle = resolveText(ep.title)
            if (mappedTitle != ep.title) {
                episodesChanged = true
                ep.copy(title = mappedTitle)
            } else {
                ep
            }
        }
        if (newTitle == detail.title && newDesc == detail.description && newAuthorName == detail.author.name && !tagsChanged && !episodesChanged) {
            return detail
        }
        return detail.copy(
            title = newTitle,
            description = newDesc,
            tags = if (tagsChanged) newTags else detail.tags,
            episodes = if (episodesChanged) newEpisodes else detail.episodes,
            author = if (newAuthorName != detail.author.name) detail.author.copy(name = newAuthorName) else detail.author
        )
    }
    fun patchPost(post: PostItem): PostItem {
        val newTitle = resolveField(post.rawTitle, post.title)
        val newDesc = resolveField(post.rawDesc, post.desc)
        val newContent = resolveField(post.rawContent, post.content)
        val newAuthorName = resolveText(post.author.name)
        var tagsChanged = false
        val newTags = post.tags.map { tag ->
            val mapped = resolveText(tag)
            if (mapped != tag) tagsChanged = true
            mapped
        }
        if (newTitle == post.title && newDesc == post.desc && newContent == post.content && newAuthorName == post.author.name && !tagsChanged) {
            return post
        }
        return post.copy(
            title = newTitle,
            desc = newDesc,
            content = newContent,
            tags = if (tagsChanged) newTags else post.tags,
            author = if (newAuthorName != post.author.name) post.author.copy(name = newAuthorName) else post.author
        )
    }
    _uiState.update { st ->
        st.copy(
            homeCatalog = st.homeCatalog.map(::patchCard),
            shortDramas = st.shortDramas.map(::patchCard),
            animeDramas = st.animeDramas.map(::patchCard),
            knownVideos = st.knownVideos.mapValues { (_, c) -> patchCard(c) },
            detailCache = st.detailCache.mapValues { (_, d) -> patchDetail(d) },
            playInfoCache = st.playInfoCache.mapValues { (_, info) ->
                val newTitle = resolveText(info.title)
                var cuesChanged = false
                val newSubtitles = info.subtitles.map { cue ->
                    val mapped = resolveText(cue.text)
                    if (mapped != cue.text) {
                        cuesChanged = true
                        cue.copy(text = mapped)
                    } else {
                        cue
                    }
                }
                if (newTitle == info.title && !cuesChanged) info
                else info.copy(
                    title = newTitle,
                    subtitles = if (cuesChanged) newSubtitles else info.subtitles
                )
            },
            channelVideos = st.channelVideos.mapValues { (_, list) -> list.map(::patchCard) },
            tagVideos = st.tagVideos.mapValues { (_, list) -> list.map(::patchCard) },
            topicVideos = st.topicVideos.mapValues { (_, list) -> list.map(::patchCard) },
            searchResults = st.searchResults.map(::patchCard),
            searchKeywords = st.searchKeywords.map(::resolveText),
            rankingItems = st.rankingItems.map { r ->
                val newTitle = resolveField(r.rawTitle, r.title)
                val newCateName = resolveText(r.cateName)
                val newTags = r.tags.map(::resolveText)
                if (newTitle == r.title && newCateName == r.cateName && newTags == r.tags) r
                else r.copy(title = newTitle, cateName = newCateName, tags = newTags)
            },
            hotSearches = st.hotSearches.map { h ->
                val newTitle = resolveField(h.rawTitle, h.title)
                if (newTitle == h.title) h else h.copy(title = newTitle)
            },
            relatedByVideo = st.relatedByVideo.mapValues { (_, list) -> list.map(::patchCard) },
            creatorVideos = st.creatorVideos.mapValues { (_, list) -> list.map(::patchCard) },
            creatorPosts = st.creatorPosts.mapValues { (_, list) -> list.map(::patchPost) },
            topics = st.topics.map { t ->
                val newTitle = resolveText(t.title)
                val newIntro = resolveText(t.intro)
                if (newTitle == t.title && newIntro == t.intro) t else t.copy(title = newTitle, intro = newIntro)
            },
            tagGroups = st.tagGroups.map { group ->
                val newGroupName = resolveText(group.name)
                var tagsChanged = false
                val newGroupTags = group.tags.map { tag ->
                    val newTagName = resolveField(tag.rawName, tag.name)
                    if (newTagName != tag.name) {
                        tagsChanged = true
                        tag.copy(name = newTagName)
                    } else tag
                }
                if (newGroupName == group.name && !tagsChanged) group
                else group.copy(
                    name = newGroupName,
                    tags = if (tagsChanged) newGroupTags else group.tags
                )
            },
            communityPosts = st.communityPosts.map(::patchPost),
            searchPostResults = st.searchPostResults.map(::patchPost),
            postDetailCache = st.postDetailCache.mapValues { (_, p) -> patchPost(p) },
            commentsByVideo = st.commentsByVideo.mapValues { (_, list) ->
                list.map { c ->
                    val newText = resolveText(c.text)
                    val newNick = resolveText(c.nickname)
                    if (newText == c.text && newNick == c.nickname) c else c.copy(text = newText, nickname = newNick)
                }
            },
            history = st.history.map { h ->
                val newTitle = resolveText(h.title)
                if (newTitle == h.title) h else h.copy(title = newTitle)
            },
            offlineEpisodes = st.offlineEpisodes.map { ep ->
                val newTitle = resolveText(ep.title)
                if (newTitle == ep.title) ep else ep.copy(title = newTitle)
            },
            activeDownloads = st.activeDownloads.mapValues { (_, dl) ->
                val base = dl.title.substringBefore(" - EP")
                val suffix = dl.title.removePrefix(base)
                val mappedBase = resolveText(base)
                if (mappedBase == base) dl else dl.copy(title = "$mappedBase$suffix")
            },
            subScreenStack = st.subScreenStack.map { sub ->
                when (sub) {
                    is SubScreen.ContextFeed -> sub.copy(
                        title = resolveText(sub.title),
                        items = sub.items.map(::patchCard)
                    )
                    is SubScreen.PostDetail -> sub.copy(post = patchPost(sub.post))
                    else -> sub
                }
            }
        )
    }
}

internal fun AuraViewModel.startSleepTimerImpl(minutes: Int) {
    sleepTimerJob?.cancel()
    if (minutes <= 0) {
        _uiState.update { it.copy(sleepTimerRemainingSec = 0) }
        showToast("Sleep timer off")
        return
    }
    val totalSec = minutes * 60
    val deadlineNano = System.nanoTime() + totalSec * 1_000_000_000L
    _uiState.update { it.copy(sleepTimerRemainingSec = totalSec) }
    showToast("Sleep timer set for $minutes min")
    sleepTimerJob = viewModelScope.launch {
        var remaining = totalSec
        var lastEmittedMinute = (remaining + 59) / 60
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            delay(1000)
            currentCoroutineContext().ensureActive()
            val leftNano = (deadlineNano - System.nanoTime()).coerceAtLeast(0L)
            remaining = ((leftNano + 999_999_999L) / 1_000_000_000L).toInt().coerceAtMost(remaining - 1).coerceAtLeast(0)
            val displayedMinute = (remaining + 59) / 60
            if (remaining == 0 || displayedMinute != lastEmittedMinute) {
                lastEmittedMinute = displayedMinute
                _uiState.update { it.copy(sleepTimerRemainingSec = remaining) }
            }
        }
        currentCoroutineContext().ensureActive()
        _uiState.update {
            it.copy(
                sleepTimerRemainingSec = 0,
                sleepTimerTriggeredCount = it.sleepTimerTriggeredCount + 1
            )
        }
        showToast("Sleep timer reached · Playback paused")
    }
}

internal fun mergePostDetailsImpl(base: PostItem, remote: PostItem): PostItem {
    val mergedCover = remote.cover.ifBlank { base.cover }
    val mergedImages = (listOf(mergedCover) + remote.images + base.images)
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
    fun pickTranslated(remoteText: String, baseText: String): String {
        val r = remoteText.trim()
        val b = baseText.trim()
        if (r.isEmpty()) return baseText
        val rIsPlaceholder = r.startsWith("Chinese Article #", ignoreCase = true) ||
            r == DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE
        val bIsPlaceholder = b.isEmpty() ||
            b.startsWith("Chinese Article #", ignoreCase = true) ||
            b == DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE
        return if (rIsPlaceholder && !bIsPlaceholder) baseText else remoteText
    }
    return base.copy(
        title = pickTranslated(remote.title, base.title),
        desc = pickTranslated(remote.desc, base.desc),
        content = pickTranslated(remote.content, base.content),
        cover = mergedCover,
        tags = remote.tags.ifEmpty { base.tags },
        hot = maxOf(base.hot, remote.hot),
        videoUrl = remote.videoUrl.ifBlank { base.videoUrl },
        videoId = if (remote.videoId > 0) remote.videoId else base.videoId,
        author = if (remote.author.name.isNotBlank()) remote.author else base.author,
        likeCount = maxOf(base.likeCount, remote.likeCount),
        commentCount = maxOf(base.commentCount, remote.commentCount),
        collectCount = maxOf(base.collectCount, remote.collectCount),
        createdAt = remote.createdAt.ifBlank { base.createdAt },
        images = mergedImages,
        rawTitle = remote.rawTitle.ifBlank { base.rawTitle },
        rawDesc = remote.rawDesc.ifBlank { base.rawDesc },
        rawContent = remote.rawContent.ifBlank { base.rawContent }
    )
}

internal fun AuraViewModel.retryPostTranslationImpl(post: PostItem) {
    if (_uiState.value.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to translate")
        return
    }
    if (!repository.isNetworkAvailable()) {
        showToast("Offline · Connect to the internet to translate")
        return
    }
    val resolved = _uiState.value.postDetailCache[post.id] ?: post
    var queued = false
    if (resolved.rawTitle.isNotBlank()) {
        HybridDramaTranslator.retryTranslation(
            com.aurastream.app.data.TranslationFieldKind.TITLE,
            resolved.rawTitle,
            resolved.title
        )
        queued = true
    }
    if (resolved.rawContent.isNotBlank()) {
        HybridDramaTranslator.retryTranslation(
            com.aurastream.app.data.TranslationFieldKind.DESC,
            resolved.rawContent
        )
        queued = true
    } else if (resolved.rawDesc.isNotBlank()) {
        HybridDramaTranslator.retryTranslation(
            com.aurastream.app.data.TranslationFieldKind.DESC,
            resolved.rawDesc
        )
        queued = true
    }
    if (!queued) {
        loadPostDetail(resolved)
    }
}

internal fun AuraViewModel.buildCommunityVideoCardImpl(post: PostItem, videoId: Int): VideoCard {
    val existing = _uiState.value.knownVideos[videoId]
    if (existing != null) return existing
    return VideoCard(
        id = videoId,
        title = post.title,
        cover = post.cover,
        description = post.content.ifBlank { post.desc },
        tags = post.tags,
        episodeCount = 1,
        totalEpisodes = 1,
        hot = post.hot,
        likeCount = post.likeCount,
        collectCount = post.collectCount,
        commentCount = post.commentCount,
        author = post.author
    )
}

internal fun AuraViewModel.loadPostDetailImpl(post: PostItem) {
    if (post.id <= 0 || !isOnlineRequestsAllowed()) return
    viewModelScope.launch {
        val remote = runSuspendCatching { api.fetchPostDetail(post.id) }.getOrNull()
        var mergedResult: PostItem = post
        _uiState.update { state ->
            val base = state.postDetailCache[post.id] ?: post
            val merged = if (remote != null) mergePostDetailsImpl(base, remote) else base
            mergedResult = merged
            state.copy(postDetailCache = state.postDetailCache + (post.id to merged))
        }
        if (mergedResult.videoId > 0) {
            ensureVideoDetailLoaded(mergedResult.videoId, 1)
        }
    }
}

internal suspend fun AuraViewModel.resolveCommunityPostTargetImpl(post: PostItem): Pair<VideoCard, PlayInfo?>? {
    val cached = _uiState.value.postDetailCache[post.id] ?: post
    var resolved = cached
    if (resolved.videoUrl.isBlank() && resolved.videoId <= 0) {
        if (!isOnlineRequestsAllowed()) return null
        val remote = runSuspendCatching { api.fetchPostDetail(post.id) }.getOrNull()
        if (remote != null) {
            resolved = mergePostDetailsImpl(resolved, remote)
            _uiState.update { state ->
                state.copy(postDetailCache = state.postDetailCache + (post.id to resolved))
            }
        }
    }
    val targetVideoId = if (resolved.videoId > 0) resolved.videoId else (AuraViewModel.COMMUNITY_POST_VIDEO_ID_OFFSET + resolved.id)

    if (resolved.videoUrl.isNotBlank()) {
        val card = buildCommunityVideoCardImpl(resolved, targetVideoId)
        val info = PlayInfo(
            id = targetVideoId,
            epNum = 1,
            duration = 0,
            title = resolved.title,
            videoUrl = resolved.videoUrl
        )
        return card to info
    }
    if (resolved.videoId > 0) {
        val card = buildCommunityVideoCardImpl(resolved, resolved.videoId)
        return card to null
    }
    val cleanTitle = resolved.title.trim()
    val canSearchByTitle = cleanTitle.length >= 2 &&
        !cleanTitle.startsWith("Chinese Article #", ignoreCase = true) &&
        !DramaTranslator.looksLikeUntranslatedPinyinWall(cleanTitle)
    if (canSearchByTitle) {
        val normalizedTarget = cleanTitle.lowercase(Locale.ROOT)
        val candidates = runSuspendCatching { api.searchVideos(cleanTitle) }.getOrDefault(emptyList())
        val matched = candidates.firstOrNull { candidate ->
            val candidateNorm = candidate.title.trim().lowercase(Locale.ROOT)
            candidateNorm == normalizedTarget ||
                (normalizedTarget.length >= 4 && (candidateNorm.contains(normalizedTarget) || normalizedTarget.contains(candidateNorm)))
        }
        if (matched != null) {
            val updated = resolved.copy(videoId = matched.id)
            _uiState.update { state ->
                state.copy(
                    postDetailCache = state.postDetailCache + (post.id to updated),
                    knownVideos = state.knownVideos + (matched.id to matched)
                )
            }
            return matched to null
        }
    }
    return null
}

internal fun AuraViewModel.watchCommunityPostVideoImpl(post: PostItem) {
    val resolved = _uiState.value.postDetailCache[post.id] ?: post
    val targetVideoId = resolveCommunityPostVideoId(resolved)
    val offlineSaved = _uiState.value.offlineEpisodes.firstOrNull {
        it.videoId == targetVideoId && it.epNum == 1
    }
    if (offlineSaved != null && _uiState.value.verifiedOfflineKeys.contains(targetVideoId to 1)) {
        val card = buildCommunityVideoCardImpl(resolved, targetVideoId)
        openDramaInFeed(card, listOf(card), epNum = 1)
        return
    }
    if (_uiState.value.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to watch online")
        return
    }
    viewModelScope.launch {
        val target = resolveCommunityPostTargetImpl(resolved)
        if (target == null) {
            showToast("No playable video attached to this thread")
            return@launch
        }
        val (card, directPlayInfo) = target
        if (directPlayInfo != null) {
            _uiState.update { state ->
                state.copy(
                    playInfoCache = state.playInfoCache + ("${card.id}:1" to directPlayInfo),
                    knownVideos = state.knownVideos + (card.id to card)
                )
            }
        }
        openDramaInFeed(card, listOf(card), epNum = 1)
    }
}

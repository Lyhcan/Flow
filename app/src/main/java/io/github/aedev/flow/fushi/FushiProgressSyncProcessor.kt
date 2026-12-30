package io.github.aedev.flow.fushi

import io.github.aedev.flow.data.local.PlayerPreferences
import io.github.aedev.flow.data.local.VideoHistoryEntry
import io.github.aedev.flow.data.local.ViewHistory
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.data.recommendation.FlowNeuroEngine
import io.github.aedev.flow.data.recommendation.InteractionType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

internal interface FushiSyncSettingsGateway {
    suspend fun isSyncProgressEnabled(): Boolean

    suspend fun isSyncRecommendationsEnabled(): Boolean

    suspend fun isWatchHistorySavingBlocked(): Boolean
}

internal interface FushiHistoryGateway {
    suspend fun getEntry(videoId: String): VideoHistoryEntry?

    suspend fun savePlaybackPosition(
        videoId: String,
        position: Long,
        duration: Long,
        title: String,
        thumbnailUrl: String,
        channelName: String,
        channelId: String,
        isShort: Boolean,
        isLocal: Boolean,
    )

    suspend fun clearVideoHistory(videoId: String)

    suspend fun restoreEntry(entry: VideoHistoryEntry)
}

internal interface FushiNeuroGateway {
    suspend fun hasLearnedWatch(videoId: String): Boolean

    suspend fun onVideoInteraction(
        video: Video,
        interactionType: InteractionType,
        percentWatched: Float,
        viewerChose: Boolean,
    )

    suspend fun awaitWrites()
}

/**
 * Serialized processor for Contract v1 progress broadcasts arriving from Fushi.
 *
 * Uses a [Mutex] so rapid `pause` + `exit` pairs never race, snapshots the prior `watch_history`
 * row before the first write to support exact `discard` rollback, and flushes [FlowNeuroEngine]
 * synchronously via [FushiNeuroGateway.awaitWrites] so cold-start background broadcasts never lose
 * learned weights to the 5 s save debounce.
 */
@Singleton
class FushiProgressSyncProcessor internal constructor(
    private val sessionStore: FushiLaunchSessionStore,
    private val settings: FushiSyncSettingsGateway,
    private val history: FushiHistoryGateway,
    private val neuro: FushiNeuroGateway,
) {
    @Inject
    constructor(
        sessionStore: FushiLaunchSessionStore,
        preferences: PlayerPreferences,
        viewHistory: ViewHistory,
        neuroEngine: FlowNeuroEngine,
    ) : this(
        sessionStore = sessionStore,
        settings =
            object : FushiSyncSettingsGateway {
                override suspend fun isSyncProgressEnabled(): Boolean = preferences.fushiSyncProgress.first()

                override suspend fun isSyncRecommendationsEnabled(): Boolean = preferences.fushiSyncRecommendations.first()

                override suspend fun isWatchHistorySavingBlocked(): Boolean = preferences.isWatchHistorySavingBlocked()
            },
        history =
            object : FushiHistoryGateway {
                override suspend fun getEntry(videoId: String): VideoHistoryEntry? = viewHistory.getEntries(listOf(videoId)).firstOrNull()

                override suspend fun savePlaybackPosition(
                    videoId: String,
                    position: Long,
                    duration: Long,
                    title: String,
                    thumbnailUrl: String,
                    channelName: String,
                    channelId: String,
                    isShort: Boolean,
                    isLocal: Boolean,
                ) {
                    viewHistory.savePlaybackPosition(
                        videoId = videoId,
                        position = position,
                        duration = duration,
                        title = title,
                        thumbnailUrl = thumbnailUrl,
                        channelName = channelName,
                        channelId = channelId,
                        isShort = isShort,
                        isLocal = isLocal,
                    )
                }

                override suspend fun clearVideoHistory(videoId: String) {
                    viewHistory.clearVideoHistory(videoId)
                }

                override suspend fun restoreEntry(entry: VideoHistoryEntry) {
                    viewHistory.restoreEntry(entry)
                }
            },
        neuro =
            object : FushiNeuroGateway {
                override suspend fun hasLearnedWatch(videoId: String): Boolean = neuroEngine.hasLearnedWatch(videoId)

                override suspend fun onVideoInteraction(
                    video: Video,
                    interactionType: InteractionType,
                    percentWatched: Float,
                    viewerChose: Boolean,
                ) {
                    neuroEngine.onVideoInteraction(video, interactionType, percentWatched, viewerChose)
                }

                override suspend fun awaitWrites() {
                    neuroEngine.awaitWrites()
                }
            },
    )

    private val mutex = Mutex()

    suspend fun process(
        activeProfileId: String,
        expectedSessionId: String,
        update: FushiProgressUpdate,
    ) {
        mutex.withLock {
            if (update.sessionId != expectedSessionId) return
            if (!FushiPlaybackPolicy.isValidYouTubeVideoId(update.videoId)) return
            if (!settings.isSyncProgressEnabled()) return

            val initialSession = sessionStore.get(expectedSessionId) ?: return
            if (initialSession.profileId != activeProfileId) return
            if (initialSession.videoId != update.videoId) return
            if (initialSession.discarded) return

            if (update.event == FushiProgressEvent.DISCARD) {
                handleDiscard(initialSession)
                return
            }

            if (initialSession.isLive || update.durationMs <= 0L) return

            var session = initialSession
            var resolvedMetadata = FushiProgressSyncPolicy.resolveMetadata(session, session.priorEntry, update)

            if (!settings.isWatchHistorySavingBlocked() && !FushiProgressSyncPolicy.isAccidentalTapForHistory(update)) {
                val existingEntry =
                    if (!session.priorHistoryCaptured) {
                        history.getEntry(session.videoId)
                    } else {
                        null
                    }
                val candidatePrior =
                    if (!session.priorHistoryCaptured) {
                        existingEntry?.let(FushiPriorHistorySnapshot::from)
                    } else {
                        session.priorEntry
                    }
                resolvedMetadata = FushiProgressSyncPolicy.resolveMetadata(session, candidatePrior, update)

                if (resolvedMetadata != null) {
                    if (!session.priorHistoryCaptured) {
                        session =
                            sessionStore.update(session.sessionId) { current ->
                                if (current.priorHistoryCaptured) {
                                    current
                                } else {
                                    current.copy(
                                        priorHistoryCaptured = true,
                                        hadPriorHistory = existingEntry != null,
                                        priorEntry = candidatePrior,
                                    )
                                }
                            } ?: return
                    }

                    val positionToSave = FushiProgressSyncPolicy.resolvedHistoryPositionMs(update)
                    history.savePlaybackPosition(
                        videoId = session.videoId,
                        position = positionToSave,
                        duration = update.durationMs,
                        title = resolvedMetadata.title,
                        thumbnailUrl = resolvedMetadata.thumbnailUrl,
                        channelName = resolvedMetadata.channelName,
                        channelId = resolvedMetadata.channelId,
                        isShort = session.isShort,
                        isLocal = false,
                    )
                }
            }

            if (update.isFinal && settings.isSyncRecommendationsEnabled()) {
                val preliminaryDecision =
                    FushiProgressSyncPolicy.decideNeuroSignal(
                        session = session,
                        update = update,
                        alreadyLearnedWatch = false,
                    )
                if (preliminaryDecision != null) {
                    val alreadyLearned =
                        if (preliminaryDecision.interactionType == InteractionType.WATCHED) {
                            neuro.hasLearnedWatch(session.videoId)
                        } else {
                            false
                        }
                    val finalDecision =
                        if (alreadyLearned) {
                            null
                        } else {
                            preliminaryDecision
                        }
                    if (finalDecision != null) {
                        val video =
                            session.toVideo(
                                durationMsOverride = update.durationMs,
                                titleOverride = resolvedMetadata?.title ?: session.title,
                                channelNameOverride = resolvedMetadata?.channelName ?: session.channelName,
                                channelIdOverride = resolvedMetadata?.channelId ?: session.channelId,
                                thumbnailUrlOverride = resolvedMetadata?.thumbnailUrl ?: session.thumbnailUrl,
                            )
                        // Suspend call + explicit flush ensures cold-start background broadcasts persist before goAsync().finish().
                        neuro.onVideoInteraction(
                            video = video,
                            interactionType = finalDecision.interactionType,
                            percentWatched = finalDecision.fractionWatched,
                            viewerChose = true,
                        )
                        neuro.awaitWrites()
                        sessionStore.update(session.sessionId) { current ->
                            current.copy(neuroOutcome = finalDecision.nextOutcome)
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleDiscard(session: FushiLaunchSession) {
        sessionStore.update(session.sessionId) { current ->
            current.copy(discarded = true)
        }
        if (!session.priorHistoryCaptured) return
        if (!session.hadPriorHistory) {
            history.clearVideoHistory(session.videoId)
        } else if (session.priorEntry != null) {
            history.restoreEntry(session.priorEntry.toVideoHistoryEntry())
        }
    }
}

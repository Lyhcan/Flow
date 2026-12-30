package io.github.aedev.flow.fushi

import io.github.aedev.flow.data.recommendation.InteractionType
import io.github.aedev.flow.utils.ThumbnailUrlResolver

enum class FushiProgressEvent(
    val wireValue: String,
) {
    CHECKPOINT(FushiContract.EVENT_CHECKPOINT),
    PAUSE(FushiContract.EVENT_PAUSE),
    EXIT(FushiContract.EVENT_EXIT),
    SWITCH(FushiContract.EVENT_SWITCH),
    COMPLETED(FushiContract.EVENT_COMPLETED),
    DISCARD(FushiContract.EVENT_DISCARD),
    ;

    companion object {
        fun fromWire(value: String?): FushiProgressEvent? = entries.firstOrNull { it.wireValue == value }
    }
}

data class FushiProgressUpdate(
    val sessionId: String,
    val videoId: String,
    val canonicalUrl: String?,
    val positionMs: Long,
    val durationMs: Long,
    val watchedRatio: Double,
    val completed: Boolean,
    val event: FushiProgressEvent,
    val isFinal: Boolean,
    val watchedMs: Long?,
    val title: String?,
    val channel: String?,
    val thumbnailUrl: String?,
)

data class ResolvedHistoryMetadata(
    val title: String,
    val channelName: String,
    val channelId: String,
    val thumbnailUrl: String,
)

data class NeuroSignalDecision(
    val interactionType: InteractionType,
    val fractionWatched: Float,
    val nextOutcome: FushiNeuroOutcome,
)

/**
 * Pure Kotlin/JVM rules implementing Contract v1 for 1-way Fushi -> Flow Tube progress sync.
 * Mirrors Flow's native thresholds from `WatchProgressSaveEffect` (3 s) and
 * `WatchSessionTracker` (10 s skip minimum, 20% watched fraction).
 */
object FushiProgressSyncPolicy {
    const val MIN_HISTORY_POSITION_MS = 3_000L
    const val MIN_SKIP_SIGNAL_POSITION_MS = 10_000L
    const val WATCHED_FRACTION = 0.20

    fun resolveWatchedRatio(
        rawRatio: Double?,
        positionMs: Long,
        durationMs: Long,
    ): Double {
        if (rawRatio != null && rawRatio.isFinite()) {
            return rawRatio.coerceIn(0.0, 1.0)
        }
        if (durationMs <= 0L) return 0.0
        return (positionMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
    }

    /**
     * Protects Watch History from accidental opens and quick bounces on resumed videos.
     * Completed events always pass.
     */
    fun isAccidentalTapForHistory(update: FushiProgressUpdate): Boolean {
        if (update.completed) return false
        if (update.positionMs < MIN_HISTORY_POSITION_MS) return true
        if (update.watchedMs != null && update.watchedMs < MIN_HISTORY_POSITION_MS) return true
        return false
    }

    fun resolvedHistoryPositionMs(update: FushiProgressUpdate): Long {
        if (update.durationMs <= 0L) return 0L
        return if (update.event == FushiProgressEvent.COMPLETED || update.positionMs >= update.durationMs) {
            update.durationMs
        } else {
            update.positionMs.coerceIn(0L, update.durationMs)
        }
    }

    /**
     * Resolves metadata using priority: launch snapshot -> prior history entry -> Fushi extras.
     * Returns null when no non-blank title is available across all three sources.
     */
    fun resolveMetadata(
        session: FushiLaunchSession,
        priorEntry: FushiPriorHistorySnapshot?,
        update: FushiProgressUpdate,
    ): ResolvedHistoryMetadata? {
        val title =
            session.title
                .trim()
                .ifEmpty { priorEntry?.title?.trim().orEmpty() }
                .ifEmpty { update.title?.trim().orEmpty() }
        if (title.isBlank()) return null

        val channelName =
            session.channelName
                .trim()
                .ifEmpty { priorEntry?.channelName?.trim().orEmpty() }
                .ifEmpty { update.channel?.trim().orEmpty() }

        val channelId =
            session.channelId
                .trim()
                .ifEmpty { priorEntry?.channelId?.trim().orEmpty() }

        val thumbnailUrl =
            FushiPlaybackPolicy.sanitizeThumbnailUrl(session.thumbnailUrl)
                ?: priorEntry
                    ?.thumbnailUrl
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                ?: FushiPlaybackPolicy.sanitizeThumbnailUrl(update.thumbnailUrl)
                ?: ThumbnailUrlResolver.buildHighQualityYoutubeThumbnail(session.videoId)

        return ResolvedHistoryMetadata(
            title = title,
            channelName = channelName,
            channelId = channelId,
            thumbnailUrl = thumbnailUrl,
        )
    }

    /**
     * Computes whether a final Fushi session event should train [io.github.aedev.flow.data.recommendation.FlowNeuroEngine],
     * enforcing native Flow thresholds and strict per-session deduplication (allowing at most a single
     * `SKIPPED -> WATCHED` upgrade).
     */
    fun decideNeuroSignal(
        session: FushiLaunchSession,
        update: FushiProgressUpdate,
        alreadyLearnedWatch: Boolean,
    ): NeuroSignalDecision? {
        if (!update.isFinal) return null
        if (update.event == FushiProgressEvent.DISCARD) return null
        if (session.discarded || session.isLive || session.isShort) return null
        if (update.durationMs <= 0L) return null
        if (!update.completed && update.watchedMs != null && update.watchedMs < MIN_HISTORY_POSITION_MS) {
            return null
        }

        val effectivePosMs = resolvedHistoryPositionMs(update)
        val fraction = (effectivePosMs.toDouble() / update.durationMs.toDouble()).coerceIn(0.0, 1.0)
        if (!update.completed && fraction < WATCHED_FRACTION && effectivePosMs < MIN_SKIP_SIGNAL_POSITION_MS) {
            return null
        }

        val desiredType =
            if (update.completed || fraction >= WATCHED_FRACTION) {
                InteractionType.WATCHED
            } else {
                InteractionType.SKIPPED
            }

        return when (desiredType) {
            InteractionType.SKIPPED -> {
                if (session.neuroOutcome != FushiNeuroOutcome.NONE) return null
                NeuroSignalDecision(
                    interactionType = InteractionType.SKIPPED,
                    fractionWatched = fraction.toFloat(),
                    nextOutcome = FushiNeuroOutcome.SKIPPED,
                )
            }

            InteractionType.WATCHED -> {
                if (session.neuroOutcome == FushiNeuroOutcome.WATCHED || alreadyLearnedWatch) return null
                NeuroSignalDecision(
                    interactionType = InteractionType.WATCHED,
                    fractionWatched = fraction.toFloat(),
                    nextOutcome = FushiNeuroOutcome.WATCHED,
                )
            }

            else -> {
                null
            }
        }
    }
}

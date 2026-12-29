package io.github.aedev.flow.fushi

import io.github.aedev.flow.data.local.dao.WatchProgress
import io.github.aedev.flow.data.localmedia.LocalMediaIds
import io.github.aedev.flow.data.model.Video

/**
 * Pure Kotlin rules for Flow Tube -> Fushi external playback hand-off.
 * Kept free of Android framework dependencies for direct JVM unit testing.
 */
object FushiPlaybackPolicy {
    const val MAX_RESUME_RATIO = 0.95
    private const val YOUTUBE_WATCH_PREFIX = "https://www.youtube.com/watch?v="
    private const val MILLIS_PER_SECOND = 1_000L

    private val INVALID_ID_CHARS = setOf('/', '?', '&', '#', ':', '\\', '%', '@')

    fun isValidYouTubeVideoId(rawId: String): Boolean {
        if (rawId.isEmpty() || LocalMediaIds.isLocal(rawId)) return false
        return rawId.none { ch ->
            ch.isWhitespace() || ch.isISOControl() || ch in INVALID_ID_CHARS
        }
    }

    fun buildCanonicalWatchUrl(videoId: String): String? {
        if (!isValidYouTubeVideoId(videoId)) return null
        return "$YOUTUBE_WATCH_PREFIX$videoId"
    }

    fun sanitizeThumbnailUrl(url: String?): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return trimmed.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
    }

    /**
     * Regular videos and active livestreams open in Fushi. Shorts, Music, upcoming premieres,
     * local device files, offline downloads, and malformed IDs stay inside Flow.
     */
    fun isEligibleForFushi(
        video: Video,
        isDownloadedOffline: Boolean,
    ): Boolean {
        if (!isValidYouTubeVideoId(video.id)) return false
        if (isDownloadedOffline) return false
        if (video.isShort || video.isMusic || video.isUpcoming) return false
        return true
    }

    /**
     * Returns a resume timestamp in milliseconds only when > 0, not live, and strictly below 95%
     * of the known duration. Explicit [explicitStartPositionMs] wins over [watchProgress].
     */
    fun resolveStartPositionMs(
        isLive: Boolean,
        explicitStartPositionMs: Long?,
        watchProgress: WatchProgress?,
        videoDurationSeconds: Int,
    ): Long? {
        if (isLive) return null
        val candidateMs = explicitStartPositionMs ?: watchProgress?.position ?: 0L
        if (candidateMs <= 0L) return null
        val durationMs =
            watchProgress?.duration?.takeIf { it > 0L }
                ?: videoDurationSeconds.takeIf { it > 0 }?.let { it * MILLIS_PER_SECOND }
                ?: 0L
        if (durationMs > 0L && candidateMs.toDouble() >= durationMs.toDouble() * MAX_RESUME_RATIO) {
            return null
        }
        return candidateMs
    }

    fun resolveTargetPackage(
        mode: FushiTargetApp,
        status: FushiInstallStatus,
    ): String? =
        when (mode) {
            FushiTargetApp.AUTO -> {
                when {
                    status.fushiInstalled -> FushiContract.FUSHI_PROD_PACKAGE
                    status.benchInstalled -> FushiContract.FUSHI_BENCH_PACKAGE
                    else -> null
                }
            }

            FushiTargetApp.FUSHI -> {
                FushiContract.FUSHI_PROD_PACKAGE.takeIf { status.fushiInstalled }
            }

            FushiTargetApp.FUSHI_BENCH -> {
                FushiContract.FUSHI_BENCH_PACKAGE.takeIf { status.benchInstalled }
            }
        }

    fun buildLaunchPayload(
        video: Video,
        targetPackage: String,
        explicitStartPositionMs: Long?,
        watchProgress: WatchProgress?,
        titleOverride: String? = null,
        thumbnailOverride: String? = null,
    ): FushiLaunchPayload? {
        val canonicalUrl = buildCanonicalWatchUrl(video.id) ?: return null
        return FushiLaunchPayload(
            targetPackage = targetPackage,
            canonicalUrl = canonicalUrl,
            videoId = video.id,
            title = (titleOverride ?: video.title).trim().takeIf { it.isNotEmpty() },
            channel = video.channelName.trim().takeIf { it.isNotEmpty() },
            thumbnailUrl = sanitizeThumbnailUrl(thumbnailOverride ?: video.thumbnailUrl),
            startMs =
                resolveStartPositionMs(
                    isLive = video.isLive,
                    explicitStartPositionMs = explicitStartPositionMs,
                    watchProgress = watchProgress,
                    videoDurationSeconds = video.duration,
                ),
        )
    }
}

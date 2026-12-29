package io.github.aedev.flow.fushi

import androidx.annotation.StringRes
import io.github.aedev.flow.R

/**
 * Verified intent and preference contract for launching YouTube videos in Fushi as an external
 * native player.
 */
object FushiContract {
    const val FUSHI_PROD_PACKAGE = "app.fushi.reader"
    const val FUSHI_BENCH_PACKAGE = "app.fushi.reader.bench"
    const val EXTERNAL_VIDEO_ACTIVITY_ALIAS = "app.fushi.reader.ExternalVideoViewAlias"
    const val MIME_VIDEO_WILDCARD = "video/*"

    const val EXTRA_CANONICAL_URL = "canonical_url"
    const val EXTRA_VIDEO_ID = "video_id"
    const val EXTRA_TITLE = "title"
    const val EXTRA_CHANNEL = "channel"
    const val EXTRA_THUMBNAIL_URL = "thumbnail_url"
    const val EXTRA_START_MS = "start_ms"
    const val EXTRA_ORIGIN_APP = "origin_app"
    const val ORIGIN_APP_FLOW_TUBE = "flow_tube"

    const val PREF_OPEN_VIDEOS_IN_FUSHI = "fushi_open_videos_enabled"
    const val PREF_FUSHI_TARGET_APP = "fushi_target_app"
}

/** User-selectable Fushi package target stored in DataStore device preferences. */
enum class FushiTargetApp(
    val prefValue: String,
    @StringRes val labelRes: Int,
) {
    AUTO("auto", R.string.fushi_target_auto),
    FUSHI("fushi", R.string.fushi_target_fushi),
    FUSHI_BENCH("fushi_bench", R.string.fushi_target_fushi_bench),
    ;

    companion object {
        fun fromPrefValue(value: String?): FushiTargetApp =
            entries.firstOrNull { it.prefValue == value } ?: AUTO
    }
}

/** Real-time installation status for both side-by-side Fushi packages. */
data class FushiInstallStatus(
    val fushiInstalled: Boolean,
    val benchInstalled: Boolean,
) {
    val anyInstalled: Boolean
        get() = fushiInstalled || benchInstalled
}

/** Validated payload passed to [FushiIntentBuilder]. */
data class FushiLaunchPayload(
    val targetPackage: String,
    val canonicalUrl: String,
    val videoId: String,
    val title: String?,
    val channel: String?,
    val thumbnailUrl: String?,
    val startMs: Long?,
)

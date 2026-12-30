package io.github.aedev.flow.fushi

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri

/** Parsed immutable identity carried by the sync [PendingIntent]'s data URI. */
data class ParsedFushiSyncUri(
    val sessionId: String,
    val profileId: String,
)

/**
 * Builds the exact `ACTION_VIEW` intent accepted by Fushi's `ExternalVideoViewAlias` and the
 * immutable-URI [PendingIntent] used for Contract v1 1-way progress sync back to Flow.
 *
 * Never adds [Intent.FLAG_ACTIVITY_NEW_DOCUMENT] so Fushi's `singleTask`, `moveTaskToBack`,
 * and PiP lifecycles work properly. Adds [Intent.FLAG_ACTIVITY_NEW_TASK] only when launched
 * from a non-Activity context.
 */
object FushiIntentBuilder {
    fun buildSyncSessionUri(
        sessionId: String,
        profileId: String,
    ): Uri =
        Uri
            .Builder()
            .scheme(FushiContract.SYNC_URI_SCHEME)
            .authority(FushiContract.SYNC_URI_HOST_SESSION)
            .appendPath(sessionId)
            .appendQueryParameter(FushiContract.SYNC_URI_QUERY_PROFILE, profileId)
            .build()

    fun parseSyncSessionUri(uri: Uri?): ParsedFushiSyncUri? {
        if (uri == null) return null
        if (uri.scheme != FushiContract.SYNC_URI_SCHEME) return null
        if (uri.host != FushiContract.SYNC_URI_HOST_SESSION) return null
        val segments = uri.pathSegments
        if (segments.size != 1) return null
        val sessionId = segments[0]
        if (sessionId.isBlank()) return null
        if (FushiContract.SYNC_URI_QUERY_PROFILE !in uri.queryParameterNames) return null
        val profileId = uri.getQueryParameter(FushiContract.SYNC_URI_QUERY_PROFILE) ?: return null
        return ParsedFushiSyncUri(sessionId = sessionId, profileId = profileId)
    }

    /**
     * Builds an explicit, mutable, non-one-shot broadcast [PendingIntent] whose session/profile
     * identity lives solely in its immutable `data` URI (never in baseIntent extras).
     */
    fun buildProgressPendingIntent(
        appContext: Context,
        sessionId: String,
        profileId: String,
    ): PendingIntent {
        val baseIntent =
            Intent(appContext, FushiProgressReceiver::class.java).apply {
                data = buildSyncSessionUri(sessionId, profileId)
            }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
        return PendingIntent.getBroadcast(appContext, sessionId.hashCode(), baseIntent, flags)
    }

    fun build(
        payload: FushiLaunchPayload,
        isActivityContext: Boolean,
        progressPendingIntent: PendingIntent? = null,
    ): Intent {
        val intent = Intent(Intent.ACTION_VIEW)
        intent.component = ComponentName(payload.targetPackage, FushiContract.EXTERNAL_VIDEO_ACTIVITY_ALIAS)
        intent.setDataAndType(payload.canonicalUrl.toUri(), FushiContract.MIME_VIDEO_WILDCARD)
        intent.putExtra(FushiContract.EXTRA_CANONICAL_URL, payload.canonicalUrl)
        intent.putExtra(FushiContract.EXTRA_VIDEO_ID, payload.videoId)
        payload.title?.let { title ->
            intent.putExtra(FushiContract.EXTRA_TITLE, title)
            intent.putExtra(Intent.EXTRA_TITLE, title)
        }
        payload.channel?.let { channel ->
            intent.putExtra(FushiContract.EXTRA_CHANNEL, channel)
        }
        payload.thumbnailUrl?.let { thumbnailUrl ->
            intent.putExtra(FushiContract.EXTRA_THUMBNAIL_URL, thumbnailUrl)
        }
        payload.startMs?.takeIf { it > 0L }?.let { startMs ->
            intent.putExtra(FushiContract.EXTRA_START_MS, startMs)
        }
        if (progressPendingIntent != null && !payload.sessionId.isNullOrBlank()) {
            intent.putExtra(FushiContract.EXTRA_SESSION_ID, payload.sessionId)
            intent.putExtra(FushiContract.EXTRA_PROGRESS_PENDING_INTENT, progressPendingIntent)
        }
        intent.putExtra(FushiContract.EXTRA_ORIGIN_APP, FushiContract.ORIGIN_APP_FLOW_TUBE)
        if (!isActivityContext) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return intent
    }
}

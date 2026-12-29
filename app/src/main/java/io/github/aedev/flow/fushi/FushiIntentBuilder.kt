package io.github.aedev.flow.fushi

import android.content.ComponentName
import android.content.Intent
import androidx.core.net.toUri

/**
 * Builds the exact `ACTION_VIEW` intent accepted by Fushi's `ExternalVideoViewAlias`.
 *
 * Never adds [Intent.FLAG_ACTIVITY_NEW_DOCUMENT] so Fushi's `singleTask`, `moveTaskToBack`,
 * and PiP lifecycles work properly. Adds [Intent.FLAG_ACTIVITY_NEW_TASK] only when launched
 * from a non-Activity context.
 */
object FushiIntentBuilder {
    fun build(
        payload: FushiLaunchPayload,
        isActivityContext: Boolean,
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
        intent.putExtra(FushiContract.EXTRA_ORIGIN_APP, FushiContract.ORIGIN_APP_FLOW_TUBE)
        if (!isActivityContext) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return intent
    }
}

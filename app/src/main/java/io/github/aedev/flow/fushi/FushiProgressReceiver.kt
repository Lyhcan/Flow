package io.github.aedev.flow.fushi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.aedev.flow.data.profile.ActiveProfile
import io.github.aedev.flow.data.profile.ProfileSwitchGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Private receiver (`android:exported="false"`) for Contract v1 1-way progress broadcasts sent by
 * Fushi via the immutable-URI [android.app.PendingIntent] created in [FushiIntentBuilder].
 */
class FushiProgressReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun processor(): FushiProgressSyncProcessor
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (ProfileSwitchGate.isSwitching) return
        val parsedUri = FushiIntentBuilder.parseSyncSessionUri(intent.data) ?: return
        val appContext = context.applicationContext
        val activeProfileId = ActiveProfile.get(appContext).id
        if (activeProfileId != parsedUri.profileId) return

        val update = parseProgressUpdate(intent, parsedUri.sessionId) ?: return
        val processor = EntryPointAccessors.fromApplication(appContext, Dependencies::class.java).processor()
        val pending = goAsync()
        scope.launch {
            try {
                val completed =
                    withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                        processor.process(
                            activeProfileId = activeProfileId,
                            expectedSessionId = parsedUri.sessionId,
                            update = update,
                        )
                        true
                    }
                if (completed == null) {
                    Log.w(TAG, "Timed out processing Fushi progress for session ${parsedUri.sessionId}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to process Fushi progress broadcast", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "FushiProgressReceiver"
        private const val RECEIVER_TIMEOUT_MS = 8_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun parseProgressUpdate(
            intent: Intent,
            expectedSessionId: String,
        ): FushiProgressUpdate? {
            val extras = intent.extras ?: return null
            val videoId = intent.getStringExtra(FushiContract.EXTRA_VIDEO_ID)?.trim().orEmpty()
            if (!FushiPlaybackPolicy.isValidYouTubeVideoId(videoId)) return null

            val sessionId = intent.getStringExtra(FushiContract.EXTRA_SESSION_ID)?.trim().orEmpty()
            if (sessionId.isEmpty() || sessionId != expectedSessionId) return null

            val event = FushiProgressEvent.fromWire(intent.getStringExtra(FushiContract.EXTRA_EVENT)) ?: return null
            val positionMs = readNonNegativeLong(extras, FushiContract.EXTRA_POSITION_MS) ?: return null
            val durationMs = readNonNegativeLong(extras, FushiContract.EXTRA_DURATION_MS) ?: return null
            val completed = readBoolean(extras, FushiContract.EXTRA_COMPLETED) ?: return null
            val isFinal = readBoolean(extras, FushiContract.EXTRA_IS_FINAL) ?: return null
            val watchedRatio =
                FushiProgressSyncPolicy.resolveWatchedRatio(
                    rawRatio = readDouble(extras, FushiContract.EXTRA_WATCHED_RATIO),
                    positionMs = positionMs,
                    durationMs = durationMs,
                )
            val watchedMs = readNonNegativeLong(extras, FushiContract.EXTRA_WATCHED_MS)

            return FushiProgressUpdate(
                sessionId = sessionId,
                videoId = videoId,
                canonicalUrl = intent.getStringExtra(FushiContract.EXTRA_CANONICAL_URL)?.trim()?.takeIf { it.isNotEmpty() },
                positionMs = positionMs,
                durationMs = durationMs,
                watchedRatio = watchedRatio,
                completed = completed,
                event = event,
                isFinal = isFinal,
                watchedMs = watchedMs,
                title = intent.getStringExtra(FushiContract.EXTRA_TITLE)?.trim()?.takeIf { it.isNotEmpty() },
                channel = intent.getStringExtra(FushiContract.EXTRA_CHANNEL)?.trim()?.takeIf { it.isNotEmpty() },
                thumbnailUrl = FushiPlaybackPolicy.sanitizeThumbnailUrl(intent.getStringExtra(FushiContract.EXTRA_THUMBNAIL_URL)),
            )
        }

        @Suppress("DEPRECATION")
        private fun readNonNegativeLong(
            extras: Bundle,
            key: String,
        ): Long? {
            if (!extras.containsKey(key)) return null
            val value =
                when (val raw = extras.get(key)) {
                    is Long -> raw
                    is Int -> raw.toLong()
                    else -> return null
                }
            return value.takeIf { it >= 0L }
        }

        @Suppress("DEPRECATION")
        private fun readDouble(
            extras: Bundle,
            key: String,
        ): Double? {
            if (!extras.containsKey(key)) return null
            return when (val raw = extras.get(key)) {
                is Double -> raw
                is Float -> raw.toDouble()
                is Long -> raw.toDouble()
                is Int -> raw.toDouble()
                else -> null
            }
        }

        @Suppress("DEPRECATION")
        private fun readBoolean(
            extras: Bundle,
            key: String,
        ): Boolean? {
            if (!extras.containsKey(key)) return null
            return extras.get(key) as? Boolean
        }
    }
}

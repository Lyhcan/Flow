package io.github.aedev.flow.fushi

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class FushiIntentBuilderTest {
    private val appContext: Application
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `builds full external player intent with exact contract and no new document flag`() {
        val payload =
            FushiLaunchPayload(
                targetPackage = FushiContract.FUSHI_BENCH_PACKAGE,
                canonicalUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                videoId = "dQw4w9WgXcQ",
                title = "Sample Video",
                channel = "Sample Channel",
                thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                startMs = 42_500L,
            )

        val intent = FushiIntentBuilder.build(payload, isActivityContext = true)

        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.component?.packageName).isEqualTo(FushiContract.FUSHI_BENCH_PACKAGE)
        assertThat(intent.component?.className).isEqualTo(FushiContract.EXTERNAL_VIDEO_ACTIVITY_ALIAS)
        assertThat(intent.data?.toString()).isEqualTo("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertThat(intent.type).isEqualTo("video/*")
        assertThat(intent.getStringExtra(FushiContract.EXTRA_CANONICAL_URL))
            .isEqualTo("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertThat(intent.getStringExtra(FushiContract.EXTRA_VIDEO_ID)).isEqualTo("dQw4w9WgXcQ")
        assertThat(intent.getStringExtra(FushiContract.EXTRA_TITLE)).isEqualTo("Sample Video")
        assertThat(intent.getStringExtra(Intent.EXTRA_TITLE)).isEqualTo("Sample Video")
        assertThat(intent.getStringExtra(FushiContract.EXTRA_CHANNEL)).isEqualTo("Sample Channel")
        assertThat(intent.getStringExtra(FushiContract.EXTRA_THUMBNAIL_URL))
            .isEqualTo("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
        assertThat(intent.getLongExtra(FushiContract.EXTRA_START_MS, -1L)).isEqualTo(42_500L)
        assertThat(intent.getStringExtra(FushiContract.EXTRA_ORIGIN_APP)).isEqualTo("flow_tube")
        assertThat(intent.hasExtra(FushiContract.EXTRA_SESSION_ID)).isFalse()
        assertThat(intent.hasExtra(FushiContract.EXTRA_PROGRESS_PENDING_INTENT)).isFalse()
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isEqualTo(0)
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_DOCUMENT).isEqualTo(0)
    }

    @Test
    fun `omits optional extras when null and adds new task flag only for non activity context`() {
        val payload =
            FushiLaunchPayload(
                targetPackage = FushiContract.FUSHI_PROD_PACKAGE,
                canonicalUrl = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
                videoId = "aqz-KE-bpKQ",
                title = null,
                channel = null,
                thumbnailUrl = null,
                startMs = null,
            )

        val intent = FushiIntentBuilder.build(payload, isActivityContext = false)

        assertThat(intent.hasExtra(FushiContract.EXTRA_TITLE)).isFalse()
        assertThat(intent.hasExtra(Intent.EXTRA_TITLE)).isFalse()
        assertThat(intent.hasExtra(FushiContract.EXTRA_CHANNEL)).isFalse()
        assertThat(intent.hasExtra(FushiContract.EXTRA_THUMBNAIL_URL)).isFalse()
        assertThat(intent.hasExtra(FushiContract.EXTRA_START_MS)).isFalse()
        assertThat(intent.hasExtra(FushiContract.EXTRA_SESSION_ID)).isFalse()
        assertThat(intent.hasExtra(FushiContract.EXTRA_PROGRESS_PENDING_INTENT)).isFalse()
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isNotEqualTo(0)
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_DOCUMENT).isEqualTo(0)
    }

    @Test
    fun `attaches session id and pending intent only when sync is enabled`() {
        val sessionId = "session-1234"
        val pi = FushiIntentBuilder.buildProgressPendingIntent(appContext, sessionId, profileId = "")
        val payload =
            FushiLaunchPayload(
                targetPackage = FushiContract.FUSHI_BENCH_PACKAGE,
                canonicalUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                videoId = "dQw4w9WgXcQ",
                title = "Video",
                channel = "Channel",
                thumbnailUrl = null,
                startMs = null,
                sessionId = sessionId,
            )

        val withSync = FushiIntentBuilder.build(payload, isActivityContext = true, progressPendingIntent = pi)
        assertThat(withSync.getStringExtra(FushiContract.EXTRA_SESSION_ID)).isEqualTo(sessionId)
        assertThat(
            IntentCompat.getParcelableExtra(withSync, FushiContract.EXTRA_PROGRESS_PENDING_INTENT, PendingIntent::class.java),
        ).isNotNull()

        val withoutSessionId =
            FushiIntentBuilder.build(payload.copy(sessionId = null), isActivityContext = true, progressPendingIntent = pi)
        assertThat(withoutSessionId.hasExtra(FushiContract.EXTRA_SESSION_ID)).isFalse()
        assertThat(withoutSessionId.hasExtra(FushiContract.EXTRA_PROGRESS_PENDING_INTENT)).isFalse()
    }

    @Test
    fun `sync session uri round trips default empty profile and encoded profile id`() {
        val defaultUri = FushiIntentBuilder.buildSyncSessionUri("uuid-1", "")
        assertThat(defaultUri.toString()).isEqualTo("flow-fushi-sync://session/uuid-1?profile=")
        assertThat(FushiIntentBuilder.parseSyncSessionUri(defaultUri))
            .isEqualTo(ParsedFushiSyncUri(sessionId = "uuid-1", profileId = ""))

        val encodedUri = FushiIntentBuilder.buildSyncSessionUri("uuid-2", "profile with/space&chars=1")
        assertThat(FushiIntentBuilder.parseSyncSessionUri(encodedUri))
            .isEqualTo(ParsedFushiSyncUri(sessionId = "uuid-2", profileId = "profile with/space&chars=1"))

        assertThat(FushiIntentBuilder.parseSyncSessionUri(null)).isNull()
        assertThat(FushiIntentBuilder.parseSyncSessionUri("https://session/uuid-1?profile=".toUri())).isNull()
        assertThat(FushiIntentBuilder.parseSyncSessionUri("flow-fushi-sync://other/uuid-1?profile=".toUri())).isNull()
        assertThat(FushiIntentBuilder.parseSyncSessionUri("flow-fushi-sync://session/uuid-1".toUri())).isNull()
        assertThat(FushiIntentBuilder.parseSyncSessionUri("flow-fushi-sync://session/a/b?profile=".toUri())).isNull()
        assertThat(FushiIntentBuilder.parseSyncSessionUri("flow-fushi-sync://session/?profile=".toUri())).isNull()
    }

    @Test
    fun `progress pending intent uses immutable uri without private extras and avoids collisions`() {
        val pi1 = FushiIntentBuilder.buildProgressPendingIntent(appContext, "session-aaa", "profile-1")
        val pi2 = FushiIntentBuilder.buildProgressPendingIntent(appContext, "session-bbb", "profile-1")

        val shadow1 = shadowOf(pi1)
        val shadow2 = shadowOf(pi2)

        assertThat(shadow1.savedIntent.component?.className).isEqualTo(FushiProgressReceiver::class.java.name)
        assertThat(shadow1.savedIntent.extras?.isEmpty ?: true).isTrue()
        assertThat(FushiIntentBuilder.parseSyncSessionUri(shadow1.savedIntent.data))
            .isEqualTo(ParsedFushiSyncUri(sessionId = "session-aaa", profileId = "profile-1"))
        assertThat(FushiIntentBuilder.parseSyncSessionUri(shadow2.savedIntent.data))
            .isEqualTo(ParsedFushiSyncUri(sessionId = "session-bbb", profileId = "profile-1"))
        assertThat(shadow1.savedIntent.data).isNotEqualTo(shadow2.savedIntent.data)
        assertThat(shadow1.flags and PendingIntent.FLAG_UPDATE_CURRENT).isNotEqualTo(0)
        assertThat(shadow1.flags and PendingIntent.FLAG_MUTABLE).isNotEqualTo(0)
        assertThat(shadow1.flags and PendingIntent.FLAG_ONE_SHOT).isEqualTo(0)
        assertThat(pi1).isNotEqualTo(pi2)
    }

    @Test
    fun `receiver parses numeric variants and rejects malformed payloads`() {
        val intFloatIntent =
            Intent().apply {
                putExtra(FushiContract.EXTRA_VIDEO_ID, "dQw4w9WgXcQ")
                putExtra(FushiContract.EXTRA_SESSION_ID, "sess-1")
                putExtra(FushiContract.EXTRA_EVENT, FushiContract.EVENT_CHECKPOINT)
                putExtra(FushiContract.EXTRA_POSITION_MS, 45_000)
                putExtra(FushiContract.EXTRA_DURATION_MS, 180_000)
                putExtra(FushiContract.EXTRA_WATCHED_RATIO, Float.NaN)
                putExtra(FushiContract.EXTRA_COMPLETED, false)
                putExtra(FushiContract.EXTRA_IS_FINAL, false)
                putExtra(FushiContract.EXTRA_WATCHED_MS, 12_000)
                putExtra(FushiContract.EXTRA_THUMBNAIL_URL, "file:///bad.jpg")
            }

        val parsed = FushiProgressReceiver.parseProgressUpdate(intFloatIntent, expectedSessionId = "sess-1")
        assertThat(parsed).isNotNull()
        assertThat(parsed?.positionMs).isEqualTo(45_000L)
        assertThat(parsed?.durationMs).isEqualTo(180_000L)
        assertThat(parsed?.watchedRatio).isWithin(0.0001).of(0.25)
        assertThat(parsed?.watchedMs).isEqualTo(12_000L)
        assertThat(parsed?.thumbnailUrl).isNull()

        val mismatchedSession = FushiProgressReceiver.parseProgressUpdate(intFloatIntent, expectedSessionId = "sess-other")
        assertThat(mismatchedSession).isNull()

        val invalidId = Intent(intFloatIntent).putExtra(FushiContract.EXTRA_VIDEO_ID, "local_12")
        assertThat(FushiProgressReceiver.parseProgressUpdate(invalidId, expectedSessionId = "sess-1")).isNull()

        val badEvent = Intent(intFloatIntent).putExtra(FushiContract.EXTRA_EVENT, "unknown_event")
        assertThat(FushiProgressReceiver.parseProgressUpdate(badEvent, expectedSessionId = "sess-1")).isNull()

        val negativePos = Intent(intFloatIntent).putExtra(FushiContract.EXTRA_POSITION_MS, -1L)
        assertThat(FushiProgressReceiver.parseProgressUpdate(negativePos, expectedSessionId = "sess-1")).isNull()
    }
}

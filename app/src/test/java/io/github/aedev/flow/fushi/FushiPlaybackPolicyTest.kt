package io.github.aedev.flow.fushi

import com.google.common.truth.Truth.assertThat
import io.github.aedev.flow.data.local.dao.WatchProgress
import io.github.aedev.flow.data.model.Video
import org.junit.Test

class FushiPlaybackPolicyTest {
    private fun video(
        id: String = "dQw4w9WgXcQ",
        title: String = "Sample video",
        channelName: String = "Sample channel",
        thumbnailUrl: String = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
        duration: Int = 600,
        isMusic: Boolean = false,
        isLive: Boolean = false,
        isShort: Boolean = false,
        isUpcoming: Boolean = false,
    ) = Video(
        id = id,
        title = title,
        channelName = channelName,
        channelId = "UC123456",
        thumbnailUrl = thumbnailUrl,
        duration = duration,
        viewCount = 1_000L,
        uploadDate = "2026-01-01",
        isMusic = isMusic,
        isLive = isLive,
        isShort = isShort,
        isUpcoming = isUpcoming,
    )

    @Test
    fun `regular video and active livestream are eligible`() {
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(), isDownloadedOffline = false)).isTrue()
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(isLive = true, duration = 0), isDownloadedOffline = false)).isTrue()
    }

    @Test
    fun `shorts music upcoming local and offline videos are ineligible`() {
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(isShort = true), isDownloadedOffline = false)).isFalse()
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(isMusic = true), isDownloadedOffline = false)).isFalse()
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(isUpcoming = true), isDownloadedOffline = false)).isFalse()
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(id = "local_42"), isDownloadedOffline = false)).isFalse()
        assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(), isDownloadedOffline = true)).isFalse()
    }

    @Test
    fun `video id validation rejects empty whitespace and url characters`() {
        val invalidIds =
            listOf(
                "",
                "   ",
                "abc def",
                "abc\tdef",
                "abc\ndef",
                "abc/def",
                "abc?t=1",
                "abc&list=1",
                "abc#frag",
                "https://evil.com",
                "javascript:alert(1)",
                "file:///sdcard/a.mp4",
                "local_12345",
            )
        invalidIds.forEach { badId ->
            assertThat(FushiPlaybackPolicy.isValidYouTubeVideoId(badId)).isFalse()
            assertThat(FushiPlaybackPolicy.buildCanonicalWatchUrl(badId)).isNull()
            assertThat(FushiPlaybackPolicy.isEligibleForFushi(video(id = badId), isDownloadedOffline = false)).isFalse()
        }
        assertThat(FushiPlaybackPolicy.buildCanonicalWatchUrl("dQw4w9WgXcQ"))
            .isEqualTo("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    }

    @Test
    fun `thumbnail url allows only http and https`() {
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("https://i.ytimg.com/a.jpg"))
            .isEqualTo("https://i.ytimg.com/a.jpg")
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("http://example.com/a.jpg"))
            .isEqualTo("http://example.com/a.jpg")
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("  https://example.com/a.jpg  "))
            .isEqualTo("https://example.com/a.jpg")
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("file:///storage/thumb.jpg")).isNull()
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("content://media/external/1")).isNull()
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("data:image/png;base64,abc")).isNull()
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("javascript:alert(1)")).isNull()
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl("   ")).isNull()
        assertThat(FushiPlaybackPolicy.sanitizeThumbnailUrl(null)).isNull()
    }

    @Test
    fun `start position obeys live zero and 95 percent rules`() {
        val partialProgress = WatchProgress(videoId = "dQw4w9WgXcQ", position = 120_000L, duration = 600_000L, timestamp = 1L)
        val almostDoneProgress = WatchProgress(videoId = "dQw4w9WgXcQ", position = 570_000L, duration = 600_000L, timestamp = 1L)
        val justBelowThreshold = WatchProgress(videoId = "dQw4w9WgXcQ", position = 569_999L, duration = 600_000L, timestamp = 1L)
        val noDurationProgress = WatchProgress(videoId = "dQw4w9WgXcQ", position = 45_000L, duration = 0L, timestamp = 1L)

        // Live never sends start_ms even with explicit position or history
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(true, 90_000L, partialProgress, 600)).isNull()

        // Explicit overrides stored progress
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, 30_000L, partialProgress, 600)).isEqualTo(30_000L)

        // Stored progress < 95% is kept; >= 95% is dropped
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, null, partialProgress, 600)).isEqualTo(120_000L)
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, null, justBelowThreshold, 600)).isEqualTo(569_999L)
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, null, almostDoneProgress, 600)).isNull()

        // Zero / negative position is dropped
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, 0L, partialProgress, 600)).isNull()
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, -10L, null, 600)).isNull()

        // Falls back to video.duration (seconds -> ms) when WatchProgress.duration is 0
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, null, noDurationProgress, 600)).isEqualTo(45_000L)
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, 95_000L, null, 100)).isNull()

        // Unknown total duration keeps positive non-live position
        assertThat(FushiPlaybackPolicy.resolveStartPositionMs(false, null, noDurationProgress, 0)).isEqualTo(45_000L)
    }

    @Test
    fun `target package resolution prefers prod in auto and respects explicit choice`() {
        val both = FushiInstallStatus(fushiInstalled = true, benchInstalled = true)
        val benchOnly = FushiInstallStatus(fushiInstalled = false, benchInstalled = true)
        val prodOnly = FushiInstallStatus(fushiInstalled = true, benchInstalled = false)
        val none = FushiInstallStatus(fushiInstalled = false, benchInstalled = false)

        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.AUTO, both))
            .isEqualTo(FushiContract.FUSHI_PROD_PACKAGE)
        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.AUTO, benchOnly))
            .isEqualTo(FushiContract.FUSHI_BENCH_PACKAGE)
        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.AUTO, prodOnly))
            .isEqualTo(FushiContract.FUSHI_PROD_PACKAGE)
        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.AUTO, none)).isNull()

        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.FUSHI, both))
            .isEqualTo(FushiContract.FUSHI_PROD_PACKAGE)
        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.FUSHI, benchOnly)).isNull()

        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.FUSHI_BENCH, both))
            .isEqualTo(FushiContract.FUSHI_BENCH_PACKAGE)
        assertThat(FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.FUSHI_BENCH, prodOnly)).isNull()
    }

    @Test
    fun `buildLaunchPayload trims optional fields and omits invalid ones`() {
        val payload =
            FushiPlaybackPolicy.buildLaunchPayload(
                video = video(title = "  My Title  ", channelName = "   ", thumbnailUrl = "file:///local.png"),
                targetPackage = FushiContract.FUSHI_BENCH_PACKAGE,
                explicitStartPositionMs = 15_000L,
                watchProgress = null,
            )
        assertThat(payload).isNotNull()
        assertThat(payload?.title).isEqualTo("My Title")
        assertThat(payload?.channel).isNull()
        assertThat(payload?.thumbnailUrl).isNull()
        assertThat(payload?.startMs).isEqualTo(15_000L)
        assertThat(payload?.canonicalUrl).isEqualTo("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    }
}

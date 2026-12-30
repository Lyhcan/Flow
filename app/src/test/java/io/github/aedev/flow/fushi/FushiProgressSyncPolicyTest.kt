package io.github.aedev.flow.fushi

import com.google.common.truth.Truth.assertThat
import io.github.aedev.flow.data.recommendation.InteractionType
import org.junit.Test

class FushiProgressSyncPolicyTest {
    private fun session(
        videoId: String = "dQw4w9WgXcQ",
        title: String = "Snapshot Title",
        channelName: String = "Snapshot Channel",
        channelId: String = "UCsnap",
        thumbnailUrl: String = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
        isLive: Boolean = false,
        isShort: Boolean = false,
        neuroOutcome: FushiNeuroOutcome = FushiNeuroOutcome.NONE,
        discarded: Boolean = false,
    ) = FushiLaunchSession(
        sessionId = "sess-1",
        profileId = "",
        launchedAtMs = 1_000L,
        videoId = videoId,
        title = title,
        channelName = channelName,
        channelId = channelId,
        thumbnailUrl = thumbnailUrl,
        durationSeconds = 600,
        isLive = isLive,
        isShort = isShort,
        neuroOutcome = neuroOutcome,
        discarded = discarded,
    )

    private fun update(
        positionMs: Long = 0L,
        durationMs: Long = 600_000L,
        completed: Boolean = false,
        event: FushiProgressEvent = FushiProgressEvent.EXIT,
        isFinal: Boolean = true,
        watchedMs: Long? = positionMs,
        title: String? = null,
        channel: String? = null,
        thumbnailUrl: String? = null,
    ) = FushiProgressUpdate(
        sessionId = "sess-1",
        videoId = "dQw4w9WgXcQ",
        canonicalUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        positionMs = positionMs,
        durationMs = durationMs,
        watchedRatio = FushiProgressSyncPolicy.resolveWatchedRatio(null, positionMs, durationMs),
        completed = completed,
        event = event,
        isFinal = isFinal,
        watchedMs = watchedMs,
        title = title,
        channel = channel,
        thumbnailUrl = thumbnailUrl,
    )

    @Test
    fun `accidental tap under 3s is ignored for history and neuro`() {
        val bounce = update(positionMs = 2_999L, watchedMs = 2_999L)
        assertThat(FushiProgressSyncPolicy.isAccidentalTapForHistory(bounce)).isTrue()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), bounce, alreadyLearnedWatch = false)).isNull()

        // Resumed video at 05:00 closed after 2s watched is also ignored unless completed.
        val resumedBounce = update(positionMs = 300_000L, watchedMs = 2_000L)
        assertThat(FushiProgressSyncPolicy.isAccidentalTapForHistory(resumedBounce)).isTrue()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), resumedBounce, alreadyLearnedWatch = false)).isNull()

        // Completed event always bypasses accidental tap filter.
        val completed = update(positionMs = 1_000L, completed = true, event = FushiProgressEvent.COMPLETED, watchedMs = 1_000L)
        assertThat(FushiProgressSyncPolicy.isAccidentalTapForHistory(completed)).isFalse()
        assertThat(FushiProgressSyncPolicy.resolvedHistoryPositionMs(completed)).isEqualTo(600_000L)
    }

    @Test
    fun `between 3s and 10s under 20 percent writes history but emits no neuro signal`() {
        val earlyExit = update(positionMs = 9_999L, durationMs = 600_000L)
        assertThat(FushiProgressSyncPolicy.isAccidentalTapForHistory(earlyExit)).isFalse()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), earlyExit, alreadyLearnedWatch = false)).isNull()
    }

    @Test
    fun `10s or more under 20 percent emits SKIPPED and 20 percent or more emits WATCHED`() {
        val skipped = update(positionMs = 10_000L, durationMs = 600_000L)
        val skippedDecision = FushiProgressSyncPolicy.decideNeuroSignal(session(), skipped, alreadyLearnedWatch = false)
        assertThat(skippedDecision?.interactionType).isEqualTo(InteractionType.SKIPPED)
        assertThat(skippedDecision?.nextOutcome).isEqualTo(FushiNeuroOutcome.SKIPPED)

        val watched = update(positionMs = 120_000L, durationMs = 600_000L)
        val watchedDecision = FushiProgressSyncPolicy.decideNeuroSignal(session(), watched, alreadyLearnedWatch = false)
        assertThat(watchedDecision?.interactionType).isEqualTo(InteractionType.WATCHED)
        assertThat(watchedDecision?.nextOutcome).isEqualTo(FushiNeuroOutcome.WATCHED)
        assertThat(watchedDecision?.fractionWatched).isWithin(0.0001f).of(0.20f)

        // Short video (< 50s) reaching >= 20% even below 10s counts as WATCHED (matches WatchSessionTracker).
        val shortClip = update(positionMs = 8_000L, durationMs = 30_000L)
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), shortClip, alreadyLearnedWatch = false)?.interactionType)
            .isEqualTo(InteractionType.WATCHED)
    }

    @Test
    fun `non final events lives shorts zero duration and discarded sessions produce no neuro signal`() {
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), update(positionMs = 300_000L, isFinal = false), false)).isNull()
        assertThat(
            FushiProgressSyncPolicy.decideNeuroSignal(
                session(),
                update(positionMs = 300_000L, event = FushiProgressEvent.DISCARD),
                false,
            ),
        ).isNull()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(discarded = true), update(positionMs = 300_000L), false)).isNull()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(isLive = true), update(positionMs = 300_000L), false)).isNull()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(isShort = true), update(positionMs = 300_000L), false)).isNull()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), update(positionMs = 300_000L, durationMs = 0L), false)).isNull()
    }

    @Test
    fun `deduplicates neuro signals and allows only single SKIPPED to WATCHED upgrade`() {
        val afterSkip = session(neuroOutcome = FushiNeuroOutcome.SKIPPED)
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(afterSkip, update(positionMs = 20_000L), false)).isNull()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(afterSkip, update(positionMs = 150_000L), false)?.interactionType)
            .isEqualTo(InteractionType.WATCHED)

        val afterWatched = session(neuroOutcome = FushiNeuroOutcome.WATCHED)
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(afterWatched, update(positionMs = 20_000L), false)).isNull()
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(afterWatched, update(positionMs = 500_000L), false)).isNull()

        // Already learned in FlowNeuroEngine blocks re-learning WATCHED.
        assertThat(FushiProgressSyncPolicy.decideNeuroSignal(session(), update(positionMs = 500_000L), alreadyLearnedWatch = true)).isNull()
    }

    @Test
    fun `resolveMetadata prioritizes snapshot then prior entry then update and rejects blank title`() {
        val prior =
            FushiPriorHistorySnapshot(
                videoId = "dQw4w9WgXcQ",
                position = 10_000L,
                duration = 600_000L,
                timestamp = 500L,
                title = "Prior Title",
                thumbnailUrl = "https://prior.example/thumb.jpg",
                channelName = "Prior Channel",
                channelId = "UCprior",
            )
        val fallbackUpdate =
            update(
                title = "Update Title",
                channel = "Update Channel",
                thumbnailUrl = "https://update.example/thumb.jpg",
            )

        val fromSnapshot = FushiProgressSyncPolicy.resolveMetadata(session(), prior, fallbackUpdate)
        assertThat(fromSnapshot?.title).isEqualTo("Snapshot Title")
        assertThat(fromSnapshot?.channelName).isEqualTo("Snapshot Channel")
        assertThat(fromSnapshot?.channelId).isEqualTo("UCsnap")
        assertThat(fromSnapshot?.thumbnailUrl).isEqualTo("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")

        val fromPrior =
            FushiProgressSyncPolicy.resolveMetadata(
                session(title = "", channelName = "", channelId = "", thumbnailUrl = ""),
                prior,
                fallbackUpdate,
            )
        assertThat(fromPrior?.title).isEqualTo("Prior Title")
        assertThat(fromPrior?.channelName).isEqualTo("Prior Channel")
        assertThat(fromPrior?.channelId).isEqualTo("UCprior")
        assertThat(fromPrior?.thumbnailUrl).isEqualTo("https://prior.example/thumb.jpg")

        val fromUpdate =
            FushiProgressSyncPolicy.resolveMetadata(
                session(title = "", channelName = "", channelId = "", thumbnailUrl = ""),
                null,
                fallbackUpdate,
            )
        assertThat(fromUpdate?.title).isEqualTo("Update Title")
        assertThat(fromUpdate?.channelName).isEqualTo("Update Channel")
        assertThat(fromUpdate?.thumbnailUrl).isEqualTo("https://update.example/thumb.jpg")

        val missingTitle = FushiProgressSyncPolicy.resolveMetadata(session(title = "  "), null, update(title = null))
        assertThat(missingTitle).isNull()
    }

    @Test
    fun `resolveWatchedRatio falls back on missing or non finite values and clamps range`() {
        assertThat(FushiProgressSyncPolicy.resolveWatchedRatio(0.42, 10L, 100L)).isWithin(0.0001).of(0.42)
        assertThat(FushiProgressSyncPolicy.resolveWatchedRatio(1.5, 10L, 100L)).isWithin(0.0001).of(1.0)
        assertThat(FushiProgressSyncPolicy.resolveWatchedRatio(-0.2, 10L, 100L)).isWithin(0.0001).of(0.0)
        assertThat(FushiProgressSyncPolicy.resolveWatchedRatio(Double.NaN, 25L, 100L)).isWithin(0.0001).of(0.25)
        assertThat(FushiProgressSyncPolicy.resolveWatchedRatio(Double.POSITIVE_INFINITY, 50L, 100L)).isWithin(0.0001).of(0.50)
        assertThat(FushiProgressSyncPolicy.resolveWatchedRatio(null, 50L, 0L)).isWithin(0.0001).of(0.0)
    }

    @Test
    fun `resolvedHistoryPositionMs preserves exact position on intermediate events even when completed is true`() {
        val intermediateEvents =
            listOf(
                FushiProgressEvent.PAUSE,
                FushiProgressEvent.CHECKPOINT,
                FushiProgressEvent.EXIT,
                FushiProgressEvent.SWITCH,
            )
        intermediateEvents.forEach { event ->
            val update = update(positionMs = 546_000L, durationMs = 600_000L, completed = true, event = event)
            assertThat(FushiProgressSyncPolicy.resolvedHistoryPositionMs(update)).isEqualTo(546_000L)
        }

        val exitDecision =
            FushiProgressSyncPolicy.decideNeuroSignal(
                session(),
                update(positionMs = 546_000L, durationMs = 600_000L, completed = true, event = FushiProgressEvent.EXIT, isFinal = true),
                alreadyLearnedWatch = false,
            )
        assertThat(exitDecision?.interactionType).isEqualTo(InteractionType.WATCHED)
        assertThat(exitDecision?.fractionWatched).isWithin(0.0001f).of(0.91f)

        val completedEvent = update(positionMs = 595_000L, durationMs = 600_000L, completed = true, event = FushiProgressEvent.COMPLETED)
        assertThat(FushiProgressSyncPolicy.resolvedHistoryPositionMs(completedEvent)).isEqualTo(600_000L)

        val exactEnd = update(positionMs = 600_000L, durationMs = 600_000L, completed = false, event = FushiProgressEvent.PAUSE)
        assertThat(FushiProgressSyncPolicy.resolvedHistoryPositionMs(exactEnd)).isEqualTo(600_000L)

        val pastEnd = update(positionMs = 605_000L, durationMs = 600_000L, completed = false, event = FushiProgressEvent.EXIT)
        assertThat(FushiProgressSyncPolicy.resolvedHistoryPositionMs(pastEnd)).isEqualTo(600_000L)

        val zeroDuration = update(positionMs = 10_000L, durationMs = 0L, completed = true, event = FushiProgressEvent.COMPLETED)
        assertThat(FushiProgressSyncPolicy.resolvedHistoryPositionMs(zeroDuration)).isEqualTo(0L)
    }
}

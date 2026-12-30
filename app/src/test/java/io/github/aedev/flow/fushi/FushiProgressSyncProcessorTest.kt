package io.github.aedev.flow.fushi

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import io.github.aedev.flow.data.local.VideoHistoryEntry
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.data.recommendation.InteractionType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class FushiProgressSyncProcessorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class FakeSettings(
        var syncProgress: Boolean = true,
        var syncRecommendations: Boolean = true,
        var historySavingBlocked: Boolean = false,
    ) : FushiSyncSettingsGateway {
        override suspend fun isSyncProgressEnabled(): Boolean = syncProgress

        override suspend fun isSyncRecommendationsEnabled(): Boolean = syncRecommendations

        override suspend fun isWatchHistorySavingBlocked(): Boolean = historySavingBlocked
    }

    private class FakeHistory(
        initialEntries: Map<String, VideoHistoryEntry> = emptyMap(),
    ) : FushiHistoryGateway {
        val entries = initialEntries.toMutableMap()
        val savedCalls = mutableListOf<Pair<Long, Long>>()
        val clearedIds = mutableListOf<String>()
        val restoredEntries = mutableListOf<VideoHistoryEntry>()

        override suspend fun getEntry(videoId: String): VideoHistoryEntry? = entries[videoId]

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
            savedCalls += position to duration
            entries[videoId] =
                VideoHistoryEntry(
                    videoId = videoId,
                    position = position,
                    duration = duration,
                    timestamp = 10_000L,
                    title = title,
                    thumbnailUrl = thumbnailUrl,
                    channelName = channelName,
                    channelId = channelId,
                    isShort = isShort,
                    isLocal = isLocal,
                )
        }

        override suspend fun clearVideoHistory(videoId: String) {
            clearedIds += videoId
            entries.remove(videoId)
        }

        override suspend fun restoreEntry(entry: VideoHistoryEntry) {
            restoredEntries += entry
            entries[entry.videoId] = entry
        }
    }

    private class FakeNeuro(
        val learnedIds: MutableSet<String> = mutableSetOf(),
    ) : FushiNeuroGateway {
        val callLog = mutableListOf<String>()
        val interactions = mutableListOf<Triple<String, InteractionType, Float>>()
        var lastVideo: Video? = null

        override suspend fun hasLearnedWatch(videoId: String): Boolean = videoId in learnedIds

        override suspend fun onVideoInteraction(
            video: Video,
            interactionType: InteractionType,
            percentWatched: Float,
            viewerChose: Boolean,
        ) {
            callLog += "onVideoInteraction"
            lastVideo = video
            interactions += Triple(video.id, interactionType, percentWatched)
            if (interactionType == InteractionType.WATCHED && percentWatched > 0.15f) {
                learnedIds += video.id
            }
        }

        override suspend fun awaitWrites() {
            callLog += "awaitWrites"
        }
    }

    private fun TestScope.newStore(): FushiLaunchSessionStore =
        FushiLaunchSessionStore(
            file = { File(folder.root, FushiLaunchSessionStore.FILE_NAME) },
            scope = backgroundScope,
            io = StandardTestDispatcher(testScheduler),
        )

    private fun launchSession(
        sessionId: String = "sess-1",
        profileId: String = "",
        videoId: String = "dQw4w9WgXcQ",
        durationSeconds: Int = 600,
    ) = FushiLaunchSession(
        sessionId = sessionId,
        profileId = profileId,
        launchedAtMs = 1_000L,
        videoId = videoId,
        title = "Sample Video",
        channelName = "Sample Channel",
        channelId = "UC123",
        thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
        durationSeconds = durationSeconds,
        tags = listOf("kotlin", "android"),
        category = "Science & Technology",
        descriptionFirstLine = "First line description",
    )

    private fun update(
        sessionId: String = "sess-1",
        videoId: String = "dQw4w9WgXcQ",
        positionMs: Long = 150_000L,
        durationMs: Long = 600_000L,
        completed: Boolean = false,
        event: FushiProgressEvent = FushiProgressEvent.EXIT,
        isFinal: Boolean = true,
        watchedMs: Long? = positionMs,
    ) = FushiProgressUpdate(
        sessionId = sessionId,
        videoId = videoId,
        canonicalUrl = "https://www.youtube.com/watch?v=$videoId",
        positionMs = positionMs,
        durationMs = durationMs,
        watchedRatio = FushiProgressSyncPolicy.resolveWatchedRatio(null, positionMs, durationMs),
        completed = completed,
        event = event,
        isFinal = isFinal,
        watchedMs = watchedMs,
        title = null,
        channel = null,
        thumbnailUrl = null,
    )

    @Test
    fun `final watched event updates history calls suspend onVideoInteraction and flushes awaitWrites in order`() =
        runTest {
            val store = newStore()
            store.recordLaunch(launchSession())
            advanceUntilIdle()

            val history = FakeHistory()
            val neuro = FakeNeuro()
            val processor = FushiProgressSyncProcessor(store, FakeSettings(), history, neuro)

            processor.process("", "sess-1", update(positionMs = 180_000L, durationMs = 600_000L))

            assertThat(history.savedCalls).containsExactly(180_000L to 600_000L)
            assertThat(neuro.interactions).hasSize(1)
            assertThat(neuro.interactions[0].second).isEqualTo(InteractionType.WATCHED)
            assertThat(neuro.interactions[0].third).isWithin(0.0001f).of(0.30f)
            assertThat(neuro.lastVideo?.tags).containsExactly("kotlin", "android")
            assertThat(neuro.callLog).containsExactly("onVideoInteraction", "awaitWrites").inOrder()
            assertThat(store.get("sess-1")?.neuroOutcome).isEqualTo(FushiNeuroOutcome.WATCHED)
        }

    @Test
    fun `completed event creates history row at full duration even without prior entry`() =
        runTest {
            val store = newStore()
            store.recordLaunch(launchSession(durationSeconds = 0))
            advanceUntilIdle()

            val history = FakeHistory()
            val neuro = FakeNeuro()
            val processor = FushiProgressSyncProcessor(store, FakeSettings(), history, neuro)

            processor.process(
                activeProfileId = "",
                expectedSessionId = "sess-1",
                update = update(positionMs = 595_000L, durationMs = 600_000L, completed = true, event = FushiProgressEvent.COMPLETED),
            )

            assertThat(history.entries["dQw4w9WgXcQ"]?.position).isEqualTo(600_000L)
            assertThat(history.entries["dQw4w9WgXcQ"]?.duration).isEqualTo(600_000L)
            assertThat(neuro.lastVideo?.duration).isEqualTo(600)
            assertThat(neuro.callLog).containsExactly("onVideoInteraction", "awaitWrites").inOrder()
        }

    @Test
    fun `discard removes newly created entry and ignores late events`() =
        runTest {
            val store = newStore()
            store.recordLaunch(launchSession())
            advanceUntilIdle()

            val history = FakeHistory()
            val neuro = FakeNeuro()
            val processor = FushiProgressSyncProcessor(store, FakeSettings(), history, neuro)

            // Checkpoint creates new row.
            processor.process("", "sess-1", update(positionMs = 60_000L, event = FushiProgressEvent.CHECKPOINT, isFinal = false))
            assertThat(history.entries).containsKey("dQw4w9WgXcQ")

            // Discard removes the new row and blocks subsequent events.
            processor.process("", "sess-1", update(positionMs = 60_000L, event = FushiProgressEvent.DISCARD, isFinal = true))
            assertThat(history.clearedIds).containsExactly("dQw4w9WgXcQ")
            assertThat(history.entries).isEmpty()
            assertThat(neuro.interactions).isEmpty()

            processor.process("", "sess-1", update(positionMs = 300_000L, event = FushiProgressEvent.EXIT, isFinal = true))
            assertThat(history.entries).isEmpty()
            assertThat(neuro.interactions).isEmpty()
        }

    @Test
    fun `discard restores exact prior entry when row existed before launch`() =
        runTest {
            val prior =
                VideoHistoryEntry(
                    videoId = "dQw4w9WgXcQ",
                    position = 42_000L,
                    duration = 600_000L,
                    timestamp = 123_456L,
                    title = "Original Title",
                    thumbnailUrl = "https://example.com/old.jpg",
                    channelName = "Original Channel",
                    channelId = "UCold",
                )
            val store = newStore()
            store.recordLaunch(launchSession())
            advanceUntilIdle()

            val history = FakeHistory(mapOf(prior.videoId to prior))
            val neuro = FakeNeuro()
            val processor = FushiProgressSyncProcessor(store, FakeSettings(), history, neuro)

            processor.process("", "sess-1", update(positionMs = 200_000L, event = FushiProgressEvent.PAUSE, isFinal = false))
            assertThat(history.entries["dQw4w9WgXcQ"]?.position).isEqualTo(200_000L)

            processor.process("", "sess-1", update(positionMs = 200_000L, event = FushiProgressEvent.DISCARD, isFinal = true))
            assertThat(history.restoredEntries).containsExactly(prior)
            assertThat(history.entries["dQw4w9WgXcQ"]).isEqualTo(prior)
            assertThat(neuro.interactions).isEmpty()
        }

    @Test
    fun `skips neuro when already learned recommendations disabled or settings turned off after launch`() =
        runTest {
            val store = newStore()
            store.recordLaunch(launchSession(sessionId = "s-learned"))
            store.recordLaunch(launchSession(sessionId = "s-noreco"))
            store.recordLaunch(launchSession(sessionId = "s-nosync"))
            advanceUntilIdle()

            val history = FakeHistory()
            val neuro = FakeNeuro(learnedIds = mutableSetOf("dQw4w9WgXcQ"))
            val learnedProc = FushiProgressSyncProcessor(store, FakeSettings(), history, neuro)
            learnedProc.process("", "s-learned", update(sessionId = "s-learned", positionMs = 300_000L))
            assertThat(history.savedCalls).hasSize(1)
            assertThat(neuro.interactions).isEmpty()

            val noRecoProc = FushiProgressSyncProcessor(store, FakeSettings(syncRecommendations = false), history, FakeNeuro())
            noRecoProc.process("", "s-noreco", update(sessionId = "s-noreco", positionMs = 300_000L))
            assertThat(history.savedCalls).hasSize(2)
            assertThat(store.get("s-noreco")?.neuroOutcome).isEqualTo(FushiNeuroOutcome.NONE)

            val noSyncHistory = FakeHistory()
            val noSyncNeuro = FakeNeuro()
            val noSyncProc = FushiProgressSyncProcessor(store, FakeSettings(syncProgress = false), noSyncHistory, noSyncNeuro)
            noSyncProc.process("", "s-nosync", update(sessionId = "s-nosync", positionMs = 300_000L))
            assertThat(noSyncHistory.savedCalls).isEmpty()
            assertThat(noSyncNeuro.interactions).isEmpty()
        }

    @Test
    fun `rejects mismatched profile or video id and deduplicates repeated final events`() =
        runTest {
            val store = newStore()
            store.recordLaunch(launchSession(sessionId = "s1", profileId = "profile-A"))
            advanceUntilIdle()

            val history = FakeHistory()
            val neuro = FakeNeuro()
            val processor = FushiProgressSyncProcessor(store, FakeSettings(), history, neuro)

            processor.process("profile-B", "s1", update(sessionId = "s1", positionMs = 150_000L))
            processor.process("profile-A", "s1", update(sessionId = "s1", videoId = "otherVideoId", positionMs = 150_000L))
            assertThat(history.savedCalls).isEmpty()
            assertThat(neuro.interactions).isEmpty()

            // First final SKIPPED, duplicate SKIPPED ignored, single upgrade to WATCHED allowed, duplicate WATCHED ignored.
            processor.process("profile-A", "s1", update(sessionId = "s1", positionMs = 20_000L))
            processor.process("profile-A", "s1", update(sessionId = "s1", positionMs = 30_000L))
            processor.process("profile-A", "s1", update(sessionId = "s1", positionMs = 180_000L))
            processor.process("profile-A", "s1", update(sessionId = "s1", positionMs = 240_000L))

            assertThat(neuro.interactions.map { it.second }).containsExactly(InteractionType.SKIPPED, InteractionType.WATCHED).inOrder()
            assertThat(neuro.callLog).containsExactly("onVideoInteraction", "awaitWrites", "onVideoInteraction", "awaitWrites").inOrder()
        }

    @Test
    fun `blocked history skips capture and write so discard leaves existing and absent history untouched`() =
        runTest {
            val prior =
                VideoHistoryEntry(
                    videoId = "dQw4w9WgXcQ",
                    position = 42_000L,
                    duration = 600_000L,
                    timestamp = 123_456L,
                    title = "Original Title",
                    thumbnailUrl = "https://example.com/old.jpg",
                    channelName = "Original Channel",
                    channelId = "UCold",
                )
            val store = newStore()
            store.recordLaunch(launchSession(sessionId = "s-with-prior"))
            store.recordLaunch(launchSession(sessionId = "s-no-prior"))
            advanceUntilIdle()

            val settings = FakeSettings(historySavingBlocked = true)

            val historyWithPrior = FakeHistory(mapOf(prior.videoId to prior))
            val procWithPrior = FushiProgressSyncProcessor(store, settings, historyWithPrior, FakeNeuro())
            procWithPrior.process(
                "",
                "s-with-prior",
                update(sessionId = "s-with-prior", positionMs = 200_000L, event = FushiProgressEvent.CHECKPOINT, isFinal = false),
            )
            assertThat(store.get("s-with-prior")?.priorHistoryCaptured).isFalse()
            assertThat(historyWithPrior.savedCalls).isEmpty()

            procWithPrior.process(
                "",
                "s-with-prior",
                update(sessionId = "s-with-prior", positionMs = 200_000L, event = FushiProgressEvent.DISCARD, isFinal = true),
            )
            assertThat(store.get("s-with-prior")?.discarded).isTrue()
            assertThat(historyWithPrior.clearedIds).isEmpty()
            assertThat(historyWithPrior.restoredEntries).isEmpty()
            assertThat(historyWithPrior.entries["dQw4w9WgXcQ"]).isEqualTo(prior)

            val historyNoPrior = FakeHistory()
            val procNoPrior = FushiProgressSyncProcessor(store, settings, historyNoPrior, FakeNeuro())
            procNoPrior.process(
                "",
                "s-no-prior",
                update(sessionId = "s-no-prior", positionMs = 200_000L, event = FushiProgressEvent.PAUSE, isFinal = false),
            )
            assertThat(store.get("s-no-prior")?.priorHistoryCaptured).isFalse()
            assertThat(historyNoPrior.savedCalls).isEmpty()

            procNoPrior.process(
                "",
                "s-no-prior",
                update(sessionId = "s-no-prior", positionMs = 200_000L, event = FushiProgressEvent.DISCARD, isFinal = true),
            )
            assertThat(store.get("s-no-prior")?.discarded).isTrue()
            assertThat(historyNoPrior.clearedIds).isEmpty()
            assertThat(historyNoPrior.restoredEntries).isEmpty()
        }

    @Test
    fun `unblocking history mid-session captures prior entry on first allowed write and restores on discard`() =
        runTest {
            val prior =
                VideoHistoryEntry(
                    videoId = "dQw4w9WgXcQ",
                    position = 55_000L,
                    duration = 600_000L,
                    timestamp = 222_222L,
                    title = "Original Title",
                    thumbnailUrl = "https://example.com/old.jpg",
                    channelName = "Original Channel",
                    channelId = "UCold",
                )
            val store = newStore()
            store.recordLaunch(launchSession(sessionId = "s-toggle"))
            advanceUntilIdle()

            val settings = FakeSettings(historySavingBlocked = true)
            val history = FakeHistory(mapOf(prior.videoId to prior))
            val processor = FushiProgressSyncProcessor(store, settings, history, FakeNeuro())

            processor.process(
                "",
                "s-toggle",
                update(sessionId = "s-toggle", positionMs = 100_000L, event = FushiProgressEvent.CHECKPOINT, isFinal = false),
            )
            assertThat(store.get("s-toggle")?.priorHistoryCaptured).isFalse()
            assertThat(history.savedCalls).isEmpty()

            settings.historySavingBlocked = false
            processor.process(
                "",
                "s-toggle",
                update(sessionId = "s-toggle", positionMs = 180_000L, event = FushiProgressEvent.CHECKPOINT, isFinal = false),
            )
            assertThat(store.get("s-toggle")?.priorHistoryCaptured).isTrue()
            assertThat(history.entries["dQw4w9WgXcQ"]?.position).isEqualTo(180_000L)

            processor.process(
                "",
                "s-toggle",
                update(sessionId = "s-toggle", positionMs = 180_000L, event = FushiProgressEvent.DISCARD, isFinal = true),
            )
            assertThat(history.restoredEntries).containsExactly(prior)
            assertThat(history.entries["dQw4w9WgXcQ"]).isEqualTo(prior)
        }
}

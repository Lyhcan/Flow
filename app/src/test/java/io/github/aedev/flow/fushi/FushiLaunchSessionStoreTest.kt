package io.github.aedev.flow.fushi

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class FushiLaunchSessionStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val storeFile: File
        get() = File(folder.root, FushiLaunchSessionStore.FILE_NAME)

    // Windows File.renameTo inside androidx.core.util.AtomicFile cannot replace an existing file;
    // Files.move(REPLACE_EXISTING) keeps the test cross-platform while Android prod uses AtomicFile.
    private fun writeReplaceExisting(
        destination: File,
        bytes: ByteArray,
    ) {
        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, "${destination.name}.tmp")
        temp.writeBytes(bytes)
        Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun TestScope.newStore(maxEntries: Int = FushiLaunchSessionStore.MAX_SESSIONS): FushiLaunchSessionStore {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return FushiLaunchSessionStore(
            file = { storeFile },
            scope = this,
            io = dispatcher,
            maxEntries = maxEntries,
            writeFile = ::writeReplaceExisting,
        )
    }

    private fun session(
        id: String,
        launchedAtMs: Long,
        title: String = "Video $id",
    ) = FushiLaunchSession(
        sessionId = id,
        profileId = "",
        launchedAtMs = launchedAtMs,
        videoId = "vid_$id",
        title = title,
        channelName = "Channel",
        channelId = "UC123",
        thumbnailUrl = "https://i.ytimg.com/vi/vid_$id/hqdefault.jpg",
        durationSeconds = 300,
    )

    @Test
    fun `persists immediately and reloads across cold start instance`() =
        runTest {
            val firstInstance = newStore()
            firstInstance.recordLaunch(session("s1", launchedAtMs = 1_000L))
            advanceUntilIdle()
            runCurrent()

            assertThat(storeFile.exists()).isTrue()

            val coldStartInstance = newStore()
            val reloaded = coldStartInstance.get("s1")
            assertThat(reloaded?.title).isEqualTo("Video s1")
            assertThat(reloaded?.videoId).isEqualTo("vid_s1")
        }

    @Test
    fun `launch before first read merges on top of existing disk sessions without overwriting them`() =
        runTest {
            val original = newStore()
            original.recordLaunch(session("old-1", launchedAtMs = 1_000L))
            original.recordLaunch(session("old-2", launchedAtMs = 2_000L))
            advanceUntilIdle()
            runCurrent()

            // Simulate process restart: new instance records a launch BEFORE calling get().
            val restarted = newStore()
            restarted.recordLaunch(session("new-3", launchedAtMs = 3_000L))
            advanceUntilIdle()
            runCurrent()

            val verifier = newStore()
            assertThat(verifier.get("old-1")).isNotNull()
            assertThat(verifier.get("old-2")).isNotNull()
            assertThat(verifier.get("new-3")).isNotNull()
        }

    @Test
    fun `caps stored sessions at maxEntries keeping the most recent launches`() =
        runTest {
            val store = newStore(maxEntries = 50)
            for (i in 1..60) {
                store.recordLaunch(session("s$i", launchedAtMs = i * 1_000L))
            }
            advanceUntilIdle()
            runCurrent()

            val reloaded = newStore(maxEntries = 50)
            assertThat(reloaded.get("s1")).isNull()
            assertThat(reloaded.get("s10")).isNull()
            assertThat(reloaded.get("s11")).isNotNull()
            assertThat(reloaded.get("s60")).isNotNull()
        }

    @Test
    fun `update persists prior history snapshot neuro outcome and discarded flag`() =
        runTest {
            val store = newStore()
            store.recordLaunch(session("s1", launchedAtMs = 1_000L))
            advanceUntilIdle()
            runCurrent()

            val prior =
                FushiPriorHistorySnapshot(
                    videoId = "vid_s1",
                    position = 30_000L,
                    duration = 300_000L,
                    timestamp = 999L,
                    title = "Old Title",
                    thumbnailUrl = "https://example.com/t.jpg",
                )
            store.update("s1") {
                it.copy(
                    priorHistoryCaptured = true,
                    hadPriorHistory = true,
                    priorEntry = prior,
                    neuroOutcome = FushiNeuroOutcome.WATCHED,
                    discarded = true,
                )
            }

            val reloaded = newStore().get("s1")
            assertThat(reloaded?.priorHistoryCaptured).isTrue()
            assertThat(reloaded?.hadPriorHistory).isTrue()
            assertThat(reloaded?.priorEntry).isEqualTo(prior)
            assertThat(reloaded?.neuroOutcome).isEqualTo(FushiNeuroOutcome.WATCHED)
            assertThat(reloaded?.discarded).isTrue()
        }

    @Test
    fun `corrupt json file recovers gracefully without crashing`() =
        runTest {
            storeFile.writeText("{not valid json!!!")
            val store = newStore()

            assertThat(store.get("missing")).isNull()
            store.recordLaunch(session("recovered", launchedAtMs = 5_000L))
            advanceUntilIdle()
            runCurrent()

            assertThat(newStore().get("recovered")).isNotNull()
        }
}

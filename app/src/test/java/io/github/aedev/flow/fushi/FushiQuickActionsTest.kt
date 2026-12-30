package io.github.aedev.flow.fushi

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import io.github.aedev.flow.data.local.entity.DownloadEntity
import io.github.aedev.flow.data.local.entity.DownloadFileType
import io.github.aedev.flow.data.local.entity.DownloadItemEntity
import io.github.aedev.flow.data.local.entity.DownloadItemStatus
import io.github.aedev.flow.data.local.entity.DownloadWithItems
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class FushiQuickActionsTest {
    private fun download(
        videoId: String,
        vararg items: DownloadItemEntity,
    ): DownloadWithItems =
        DownloadWithItems(
            download = DownloadEntity(videoId = videoId, title = "Title $videoId", uploader = "Uploader"),
            items = items.toList(),
        )

    private fun item(
        videoId: String,
        fileType: DownloadFileType,
        status: DownloadItemStatus,
    ): DownloadItemEntity =
        DownloadItemEntity(
            videoId = videoId,
            fileType = fileType,
            fileName = "$videoId.${fileType.name.lowercase()}",
            filePath = "/tmp/$videoId.${fileType.name.lowercase()}",
            status = status,
        )

    @Test
    fun `findComponentActivity unwraps direct themed and nested context wrappers`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).get()
        val themed = ContextThemeWrapper(activity, android.R.style.Theme_DeviceDefault)
        val nested = ContextWrapper(themed)

        assertThat(activity.findComponentActivity()).isSameInstanceAs(activity)
        assertThat(themed.findComponentActivity()).isSameInstanceAs(activity)
        assertThat(nested.findComponentActivity()).isSameInstanceAs(activity)
    }

    @Test
    fun `findComponentActivity returns null for application and null-base wrappers`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val wrappedApp = ContextWrapper(appContext)
        val nullBase = ContextWrapper(null)

        assertThat(appContext.findComponentActivity()).isNull()
        assertThat(wrappedApp.findComponentActivity()).isNull()
        assertThat(nullBase.findComponentActivity()).isNull()
    }

    @Test
    fun `extractOfflineVideoDownloadIds includes only completed non-audio-only downloads with items`() {
        val downloads =
            listOf(
                download("vid_done", item("vid_done", DownloadFileType.VIDEO, DownloadItemStatus.COMPLETED)),
                download(
                    "muxed_done",
                    item("muxed_done", DownloadFileType.VIDEO, DownloadItemStatus.COMPLETED),
                    item("muxed_done", DownloadFileType.AUDIO, DownloadItemStatus.COMPLETED),
                ),
                download("audio_only", item("audio_only", DownloadFileType.AUDIO, DownloadItemStatus.COMPLETED)),
                download("vid_downloading", item("vid_downloading", DownloadFileType.VIDEO, DownloadItemStatus.DOWNLOADING)),
                download("vid_failed", item("vid_failed", DownloadFileType.VIDEO, DownloadItemStatus.FAILED)),
                download("vid_paused", item("vid_paused", DownloadFileType.VIDEO, DownloadItemStatus.PAUSED)),
                download("vid_pending", item("vid_pending", DownloadFileType.VIDEO, DownloadItemStatus.PENDING)),
                download("vid_empty"),
            )

        assertThat(extractOfflineVideoDownloadIds(downloads)).containsExactly("vid_done", "muxed_done")
    }
}

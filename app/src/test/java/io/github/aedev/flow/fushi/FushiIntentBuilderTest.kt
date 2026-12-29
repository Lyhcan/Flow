package io.github.aedev.flow.fushi

import android.app.Application
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class FushiIntentBuilderTest {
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
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isNotEqualTo(0)
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_DOCUMENT).isEqualTo(0)
    }
}

package io.github.aedev.flow.fushi

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.aedev.flow.R
import io.github.aedev.flow.data.local.PlayerPreferences
import io.github.aedev.flow.data.local.WatchProgressStore
import io.github.aedev.flow.data.local.dao.WatchProgress
import io.github.aedev.flow.data.local.entity.DownloadItemStatus
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.data.video.VideoDownloadManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Abstraction used by [io.github.aedev.flow.ui.screens.player.PlaybackRequestController]. */
interface FushiPlaybackInterception {
    fun isInterceptEnabled(): Boolean

    fun tryInterceptPlayback(
        video: Video,
        startPositionMs: Long?,
        onBeforeLaunch: () -> Unit,
    ): Boolean

    fun openDirectly(
        launchContext: Context,
        video: Video,
        titleOverride: String?,
        thumbnailOverride: String?,
        watchProgressOverride: WatchProgress?,
        isDownloadedOffline: Boolean,
        onBeforeLaunch: () -> Unit,
    ): Boolean

    companion object {
        val DISABLED: FushiPlaybackInterception =
            object : FushiPlaybackInterception {
                override fun isInterceptEnabled(): Boolean = false

                override fun tryInterceptPlayback(
                    video: Video,
                    startPositionMs: Long?,
                    onBeforeLaunch: () -> Unit,
                ): Boolean = false

                override fun openDirectly(
                    launchContext: Context,
                    video: Video,
                    titleOverride: String?,
                    thumbnailOverride: String?,
                    watchProgressOverride: WatchProgress?,
                    isDownloadedOffline: Boolean,
                    onBeforeLaunch: () -> Unit,
                ): Boolean = false
            }
    }
}

/**
 * Coordinates Fushi package resolution, intent launch, fallback toast messaging, and creation of
 * the per-ViewModel [FushiPlaybackBridge].
 */
@Singleton
class FushiPlaybackCoordinator
    @Inject
    constructor(
        @ApplicationContext private val appContext: Context,
        private val preferences: PlayerPreferences,
        private val installProbe: FushiInstallationProbe,
        private val watchProgressStore: WatchProgressStore,
        private val videoDownloadManager: VideoDownloadManager,
    ) {
        fun probeInstallStatus(): FushiInstallStatus = installProbe.probe()

        fun createSessionBridge(scope: CoroutineScope): FushiPlaybackBridge =
            FushiPlaybackBridge(
                coordinator = this,
                appContext = appContext,
                preferences = preferences,
                watchProgressStore = watchProgressStore,
                videoDownloadManager = videoDownloadManager,
                scope = scope,
            )

        internal fun launchVideo(
            launchContext: Context,
            targetMode: FushiTargetApp,
            video: Video,
            explicitStartPositionMs: Long?,
            watchProgress: WatchProgress?,
            titleOverride: String?,
            thumbnailOverride: String?,
            onBeforeLaunch: () -> Unit,
        ): Boolean {
            val status = installProbe.probe()
            val targetPackage = FushiPlaybackPolicy.resolveTargetPackage(targetMode, status)
            if (targetPackage == null) {
                showTargetToast(R.string.fushi_app_not_installed, targetMode)
                return false
            }
            val payload =
                FushiPlaybackPolicy.buildLaunchPayload(
                    video = video,
                    targetPackage = targetPackage,
                    explicitStartPositionMs = explicitStartPositionMs,
                    watchProgress = watchProgress,
                    titleOverride = titleOverride,
                    thumbnailOverride = thumbnailOverride,
                ) ?: return false

            val intent = FushiIntentBuilder.build(payload, isActivityContext = launchContext is Activity)
            onBeforeLaunch()
            return try {
                launchContext.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                showTargetToast(R.string.fushi_open_failed, targetMode)
                false
            } catch (_: SecurityException) {
                showTargetToast(R.string.fushi_open_failed, targetMode)
                false
            }
        }

        private fun targetDisplayName(targetMode: FushiTargetApp): String =
            when (targetMode) {
                FushiTargetApp.FUSHI_BENCH -> appContext.getString(R.string.fushi_target_fushi_bench)
                FushiTargetApp.FUSHI,
                FushiTargetApp.AUTO,
                -> appContext.getString(R.string.fushi_target_fushi)
            }

        private fun showTargetToast(
            messageRes: Int,
            targetMode: FushiTargetApp,
        ) {
            Toast.makeText(appContext, appContext.getString(messageRes, targetDisplayName(targetMode)), Toast.LENGTH_SHORT).show()
        }
    }

/**
 * Eagerly collects Fushi settings inside the player ViewModel's scope so tap-time interception
 * runs in 0 ms without blocking the UI or depending on an active UI collector.
 *
 * When [openVideosInFushi] is false, neither [WatchProgressStore] nor [VideoDownloadManager]
 * is collected, keeping overhead at zero while the integration is turned off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FushiPlaybackBridge internal constructor(
    private val coordinator: FushiPlaybackCoordinator,
    private val appContext: Context,
    preferences: PlayerPreferences,
    watchProgressStore: WatchProgressStore,
    videoDownloadManager: VideoDownloadManager,
    scope: CoroutineScope,
) : FushiPlaybackInterception {
    val openVideosInFushi: StateFlow<Boolean> =
        preferences.openVideosInFushi.stateIn(scope, SharingStarted.Eagerly, false)

    val fushiTargetApp: StateFlow<FushiTargetApp> =
        preferences.fushiTargetApp.stateIn(scope, SharingStarted.Eagerly, FushiTargetApp.AUTO)

    @Volatile
    private var watchProgressMap: Map<String, WatchProgress> = emptyMap()

    @Volatile
    private var downloadedVideoIds: Set<String> = emptySet()

    init {
        scope.launch {
            openVideosInFushi
                .flatMapLatest { enabled ->
                    if (enabled) watchProgressStore.entries else flowOf(emptyMap())
                }.collect { watchProgressMap = it }
        }
        scope.launch {
            openVideosInFushi
                .flatMapLatest { enabled ->
                    if (enabled) {
                        videoDownloadManager.allDownloads.map { list ->
                            list
                                .asSequence()
                                .filter { it.overallStatus == DownloadItemStatus.COMPLETED && !it.isAudioOnly && it.items.isNotEmpty() }
                                .map { it.download.videoId }
                                .toSet()
                        }
                    } else {
                        flowOf(emptySet())
                    }
                }.collect { downloadedVideoIds = it }
        }
    }

    override fun isInterceptEnabled(): Boolean = openVideosInFushi.value

    override fun tryInterceptPlayback(
        video: Video,
        startPositionMs: Long?,
        onBeforeLaunch: () -> Unit,
    ): Boolean {
        if (!openVideosInFushi.value) return false
        if (!FushiPlaybackPolicy.isEligibleForFushi(video, isDownloadedOffline = video.id in downloadedVideoIds)) {
            return false
        }
        return coordinator.launchVideo(
            launchContext = appContext,
            targetMode = fushiTargetApp.value,
            video = video,
            explicitStartPositionMs = startPositionMs,
            watchProgress = watchProgressMap[video.id],
            titleOverride = null,
            thumbnailOverride = null,
            onBeforeLaunch = onBeforeLaunch,
        )
    }

    override fun openDirectly(
        launchContext: Context,
        video: Video,
        titleOverride: String?,
        thumbnailOverride: String?,
        watchProgressOverride: WatchProgress?,
        isDownloadedOffline: Boolean,
        onBeforeLaunch: () -> Unit,
    ): Boolean {
        if (!FushiPlaybackPolicy.isEligibleForFushi(video, isDownloadedOffline = isDownloadedOffline || video.id in downloadedVideoIds)) {
            return false
        }
        return coordinator.launchVideo(
            launchContext = launchContext,
            targetMode = fushiTargetApp.value,
            video = video,
            explicitStartPositionMs = null,
            watchProgress = watchProgressOverride ?: watchProgressMap[video.id],
            titleOverride = titleOverride,
            thumbnailOverride = thumbnailOverride,
            onBeforeLaunch = onBeforeLaunch,
        )
    }
}

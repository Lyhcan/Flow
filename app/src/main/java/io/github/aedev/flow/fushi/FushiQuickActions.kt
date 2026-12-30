package io.github.aedev.flow.fushi

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.aedev.flow.R
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.ui.components.shared.card.LocalVideoWatchProgress
import io.github.aedev.flow.ui.components.shared.quickactions.QuickActionRow
import io.github.aedev.flow.ui.components.shared.quickactions.actionRow
import io.github.aedev.flow.ui.screens.player.VideoPlayerViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

internal fun Context.findComponentActivity(): ComponentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        val next = current.baseContext
        if (next == null || next === current) return null
        current = next
    }
    return current as? ComponentActivity
}

/**
 * Lightweight Hilt-backed holder exposing completed offline **video** download IDs (excluding
 * audio-only downloads) from the same source used by [FushiPlaybackBridge].
 */
@HiltViewModel
class FushiQuickActionsViewModel
    @Inject
    constructor(
        coordinator: FushiPlaybackCoordinator,
    ) : ViewModel() {
        val offlineVideoDownloadIds: StateFlow<Set<String>?> =
            coordinator
                .offlineVideoDownloadIds()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    }

/**
 * Contextual playback row for the centralized video overflow menu (`...`):
 * - When `Open videos in Fushi` is ON: offers `Play in Flow` (forces built-in player with normal resume).
 * - When `Open videos in Fushi` is OFF and at least one Fushi package is installed: offers `Watch in Fushi`.
 * - Hidden for Shorts, Music, upcoming premieres, local files, and completed offline video downloads
 *   (audio-only downloads remain eligible).
 */
@Composable
internal fun fushiPlaybackActionRow(
    video: Video,
    title: String,
    thumbnailUrl: String,
    isDownloaded: Boolean,
    onDismiss: () -> Unit,
): QuickActionRow? {
    if (!FushiPlaybackPolicy.isEligibleForFushi(video, isDownloadedOffline = false)) return null
    val context = LocalContext.current
    val activity = (LocalActivity.current as? ComponentActivity) ?: context.findComponentActivity() ?: return null
    val isOfflineVideoDownload =
        if (!isDownloaded) {
            false
        } else {
            val quickActionsViewModel: FushiQuickActionsViewModel = hiltViewModel(activity)
            val offlineVideoIds by quickActionsViewModel.offlineVideoDownloadIds.collectAsStateWithLifecycle()
            offlineVideoIds?.contains(video.id) ?: true
        }
    if (!FushiPlaybackPolicy.isEligibleForFushi(video, isDownloadedOffline = isOfflineVideoDownload)) return null

    val playerViewModel: VideoPlayerViewModel = hiltViewModel(activity)
    val openInFushi by playerViewModel.fushiOpenVideos.collectAsStateWithLifecycle()
    val watchProgressStore = LocalVideoWatchProgress.current

    return if (openInFushi) {
        actionRow(
            key = "play_in_flow",
            icon = Icons.Outlined.PlayArrow,
            title = stringResource(R.string.fushi_play_in_flow),
            supporting = stringResource(R.string.fushi_play_in_flow_desc),
        ) {
            playerViewModel.playVideo(video, userOpened = true, startPositionMs = null, forceInternal = true)
            onDismiss()
        }
    } else {
        val installStatus = remember(video.id) { playerViewModel.probeFushiInstallStatus() }
        if (!installStatus.anyInstalled) return null
        actionRow(
            key = "watch_in_fushi",
            icon = Icons.AutoMirrored.Outlined.OpenInNew,
            title = stringResource(R.string.fushi_watch_in_fushi),
        ) {
            val progress = watchProgressStore.entryFor(video.id)
            playerViewModel.openInFushi(
                launchContext = activity,
                video = video,
                titleOverride = title,
                thumbnailOverride = thumbnailUrl,
                watchProgressOverride = progress,
                isDownloadedOffline = isOfflineVideoDownload,
            )
            onDismiss()
        }
    }
}

package io.github.aedev.flow.fushi

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.aedev.flow.R
import io.github.aedev.flow.ui.components.settings.SettingsListScope
import io.github.aedev.flow.ui.components.settings.choice
import io.github.aedev.flow.ui.components.settings.switch
import io.github.aedev.flow.ui.components.shared.FlowChoice
import io.github.aedev.flow.ui.components.shared.FlowChoiceDialog
import io.github.aedev.flow.ui.screens.settings.index.IntegrationsIndex
import kotlinx.coroutines.flow.StateFlow

/** Settings -> Integrations section for launching regular videos in Fushi. */
internal fun SettingsListScope.fushiSection(
    openVideosInFushi: StateFlow<Boolean>,
    onOpenVideosInFushiChange: (Boolean) -> Unit,
    targetApp: FushiTargetApp,
    installStatus: FushiInstallStatus,
    onPickTargetApp: () -> Unit,
    syncProgress: StateFlow<Boolean>,
    onSyncProgressChange: (Boolean) -> Unit,
    syncProgressEnabled: Boolean,
    syncRecommendations: StateFlow<Boolean>,
    onSyncRecommendationsChange: (Boolean) -> Unit,
) {
    group(key = "integrations.fushi.group", header = R.string.fushi_settings_title) {
        switch(
            entry = IntegrationsIndex.fushiOpenVideos,
            state = openVideosInFushi,
            onCheckedChange = onOpenVideosInFushiChange,
            icon = Icons.AutoMirrored.Outlined.OpenInNew,
        )
        choice(
            entry = IntegrationsIndex.fushiTargetApp,
            onClick = onPickTargetApp,
            enabled = true,
        ) {
            fushiTargetSummary(targetApp, installStatus)
        }
        switch(
            entry = IntegrationsIndex.fushiSyncProgress,
            state = syncProgress,
            onCheckedChange = onSyncProgressChange,
        )
        switch(
            entry = IntegrationsIndex.fushiSyncRecommendations,
            state = syncRecommendations,
            onCheckedChange = onSyncRecommendationsChange,
            enabled = syncProgressEnabled,
        )
    }
}

/** Material 3 picker dialog for choosing Auto, Fushi, or Fushi Bench with real install status. */
@Composable
internal fun FushiTargetDialog(
    selected: FushiTargetApp,
    installStatus: FushiInstallStatus,
    onSelect: (FushiTargetApp) -> Unit,
    onDismiss: () -> Unit,
) {
    FlowChoiceDialog(
        title = stringResource(R.string.fushi_target_app_title),
        options =
            FushiTargetApp.entries.map { option ->
                FlowChoice(
                    value = option,
                    label = stringResource(option.labelRes),
                    supportingText = fushiOptionDetail(option, installStatus),
                )
            },
        selected = selected,
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

@Composable
private fun fushiTargetSummary(
    targetApp: FushiTargetApp,
    installStatus: FushiInstallStatus,
): String =
    when (targetApp) {
        FushiTargetApp.AUTO -> {
            fushiAutoResolvedText(installStatus)
        }

        FushiTargetApp.FUSHI -> {
            stringResource(
                R.string.fushi_target_with_status,
                stringResource(R.string.fushi_target_fushi),
                stringResource(if (installStatus.fushiInstalled) R.string.fushi_status_installed else R.string.fushi_status_not_installed),
            )
        }

        FushiTargetApp.FUSHI_BENCH -> {
            stringResource(
                R.string.fushi_target_with_status,
                stringResource(R.string.fushi_target_fushi_bench),
                stringResource(if (installStatus.benchInstalled) R.string.fushi_status_installed else R.string.fushi_status_not_installed),
            )
        }
    }

@Composable
private fun fushiOptionDetail(
    option: FushiTargetApp,
    installStatus: FushiInstallStatus,
): String =
    when (option) {
        FushiTargetApp.AUTO -> {
            fushiAutoResolvedText(installStatus)
        }

        FushiTargetApp.FUSHI -> {
            stringResource(if (installStatus.fushiInstalled) R.string.fushi_status_installed else R.string.fushi_status_not_installed)
        }

        FushiTargetApp.FUSHI_BENCH -> {
            stringResource(if (installStatus.benchInstalled) R.string.fushi_status_installed else R.string.fushi_status_not_installed)
        }
    }

@Composable
private fun fushiAutoResolvedText(installStatus: FushiInstallStatus): String {
    val resolvedName =
        when (FushiPlaybackPolicy.resolveTargetPackage(FushiTargetApp.AUTO, installStatus)) {
            FushiContract.FUSHI_PROD_PACKAGE -> stringResource(R.string.fushi_target_fushi)
            FushiContract.FUSHI_BENCH_PACKAGE -> stringResource(R.string.fushi_target_fushi_bench)
            else -> stringResource(R.string.fushi_status_not_installed)
        }
    return stringResource(R.string.fushi_target_auto_resolved, resolvedName)
}

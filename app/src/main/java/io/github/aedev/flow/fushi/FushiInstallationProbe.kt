package io.github.aedev.flow.fushi

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Checks which side-by-side Fushi packages are installed on this device. */
@Singleton
class FushiInstallationProbe
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        fun probe(): FushiInstallStatus =
            FushiInstallStatus(
                fushiInstalled = isInstalled(FushiContract.FUSHI_PROD_PACKAGE),
                benchInstalled = isInstalled(FushiContract.FUSHI_BENCH_PACKAGE),
            )

        private fun isInstalled(packageName: String): Boolean =
            try {
                val pm = context.packageManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, 0)
                }
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
    }

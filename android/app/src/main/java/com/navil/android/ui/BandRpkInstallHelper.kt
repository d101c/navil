package com.navil.android.ui

import com.navil.android.BandNavApplication
import com.navil.android.service.MiBandSppClient

/** Shared helper for installing the bundled RPK from BandHomeFragment and BandSetupFragment. */
internal suspend fun BandNavApplication.installBundledRpkWithLog(): MiBandSppClient.AuthReport {
    val ble = bleManager
    val report = sppClient.installBundledRpk(preferences) { msg -> ble.logExternal(msg) }
    ble.logExternal(report.details)
    return report
}

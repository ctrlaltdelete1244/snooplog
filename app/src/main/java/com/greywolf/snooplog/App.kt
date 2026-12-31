package com.greywolf.snooplog

import android.app.Application
import android.os.Build
import android.util.Log
import com.greywolf.snooplog.cloud.UploadJob
import com.greywolf.uplink.Uplink
import com.greywolf.uplink.UplinkConfig

class App : Application() {
    companion object {
        const val VERSION = BuildConfig.VERSION_NAME
        const val VIEWER_URL = "https://ctrlaltdelete1244.github.io/snooplog/"
    }

    override fun onCreate() {
        super.onCreate()
        // Robolectric runs the real Application: keep tests off the network.
        if (Build.FINGERPRINT == "robolectric") return
        try {
            Uplink.init(this, UplinkConfig(
                manifestFileId = BuildConfig.UPLINK_MANIFEST_ID,
                signerSha256 = listOf(BuildConfig.UPLINK_SIGNER),
                appName = "Snooplog",
                accentColors = intArrayOf(0xFF3DDC84.toInt(), 0xFF9AF5C4.toInt()),
                notificationIcon = R.drawable.ic_stat,
                retryAbortedInstallOnce = true,
                securitySettingsFallback = false,
            ))
        } catch (e: Exception) {
            Log.w("Snooplog", "Uplink init failed", e)
        }
        // A new process has no live capture: close sessions a killed process left open, and put interrupted
        // uploads back in the retry queue.
        runCatching {
            val store = SessionStore(this); val auto = Prefs(this).autoUpload
            for (s in store.all()) {
                if (s.ended && s.cloud != CloudState.UPLOADING) continue
                store.update(s.id) {
                    it.copy(endedAt = it.endedAt ?: store.logFile(it.id).lastModified().takeIf { m -> m > 0 } ?: System.currentTimeMillis(),
                        cloud = if (it.cloud == CloudState.UPLOADING || auto) CloudState.PENDING else it.cloud)
                }
            }
            UploadJob.scheduleIfNeeded(this)
        }
    }
}

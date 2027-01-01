package com.velavpn.client

import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.velavpn.client.core.vpn.GeoAssetSyncWorker
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.ProcessHelper
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.data.prefs.AppPrefsStore
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltAndroidApp
class VelaApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var prefsStore: AppPrefsStore

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()

        if (ProcessHelper.isMainProcess(this)) {
            VpnIpcBridge.registerMainProcessReceiver(this)
            // Defer disk crash read & KeyStore-backed prefs init off the main thread during cold start.
            Thread({
                loadLastCrashReport()
                runCatching {
                    GeoAssetSyncWorker.syncSchedule(this, prefsStore.autoUpdateGeoEnabled)
                }
            }, "vela-app-init").start()
        }
    }

    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val proc = ProcessHelper.currentProcessName(this)
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val report = buildString {
                    appendLine("Time: $ts")
                    appendLine("Process: $proc")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Exception: ${throwable::class.java.name}: ${throwable.message}")
                    appendLine()
                    appendLine(throwable.stackTraceToString())
                }
                crashFile(this).writeText(report)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun loadLastCrashReport() {
        runCatching {
            val file = crashFile(this)
            if (file.exists() && file.length() > 0L) {
                val text = file.readText()
                VpnRuntimeState.setLastCrash(text)
                val firstLine = text.lineSequence().firstOrNull { it.startsWith("Exception:") }
                    ?: "Uncaught crash recorded on previous run"
                VpnRuntimeState.appendLog("Previous crash detected: $firstLine", LogSource.APP)
            }
        }
    }

    companion object {
        private const val CRASH_FILE_NAME = "last_crash.txt"

        fun crashFile(context: Context): File = File(context.filesDir, CRASH_FILE_NAME)

        fun clearLastCrashReport(context: Context) {
            runCatching { crashFile(context).delete() }
            VpnRuntimeState.setLastCrash(null)
        }
    }
}

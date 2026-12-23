package com.happvpn.client

import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.happvpn.client.core.vpn.LogSource
import com.happvpn.client.core.vpn.ProcessHelper
import com.happvpn.client.core.vpn.VpnIpcBridge
import com.happvpn.client.core.vpn.VpnRuntimeState
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltAndroidApp
class HappVpnApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()

        if (ProcessHelper.isMainProcess(this)) {
            VpnIpcBridge.registerMainProcessReceiver(this)
            loadLastCrashReport()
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

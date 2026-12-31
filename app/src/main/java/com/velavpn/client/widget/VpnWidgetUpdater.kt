package com.velavpn.client.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import com.velavpn.client.R
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.db.ServerNodeDao
import com.velavpn.client.data.db.SubscriptionDao
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.ui.MainActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object VpnWidgetUpdater {

    private const val TAG = "VpnWidgetUpdater"

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WidgetEntryPoint {
        fun prefsStore(): AppPrefsStore
        fun serverNodeDao(): ServerNodeDao
        fun subscriptionDao(): SubscriptionDao
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateMutex = Mutex()

    fun updateAllAsync(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            updateAll(appCtx)
        }
    }

    suspend fun updateAll(context: Context) {
        val appCtx = context.applicationContext
        updateMutex.withLock {
            try {
                doUpdateAll(appCtx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = "[Widget] update failed: ${t::class.java.simpleName}: ${t.message}"
                Log.e(TAG, msg, t)
                runCatching { VpnRuntimeState.appendLog(msg, LogSource.APP) }
            }
        }
    }

    private suspend fun doUpdateAll(appCtx: Context) {
        val manager = AppWidgetManager.getInstance(appCtx) ?: return
        val component = ComponentName(appCtx, VpnWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return

        val ep = EntryPointAccessors.fromApplication(appCtx, WidgetEntryPoint::class.java)
        val prefs = ep.prefsStore()
        val node = withContext(Dispatchers.IO) {
            val statusSnapshot = VpnRuntimeState.status.value
            val nodeIdSnapshot = VpnRuntimeState.activeNodeId.value
            val targetId = if (statusSnapshot != VpnStatus.DISCONNECTED && nodeIdSnapshot != null) {
                nodeIdSnapshot
            } else {
                prefs.selectedNodeId
            }
            (if (targetId != null) ep.serverNodeDao().findById(targetId) else null)
                ?: ep.subscriptionDao().getSubscriptionsWithNodesOnce().firstOrNull()?.nodes?.firstOrNull()
        }

        // Re-read latest status after DB fetch so a racing CONNECTED -> PAUSED transition is never overwritten.
        val runtimeStatus = VpnRuntimeState.status.value
        val activeRuntimeName = VpnRuntimeState.activeNodeName.value
        val activeRuntimeNodeId = VpnRuntimeState.activeNodeId.value
        val useActiveName = runtimeStatus != VpnStatus.DISCONNECTED && !activeRuntimeName.isNullOrBlank()
        val model = VpnWidgetFormatter.format(
            status = runtimeStatus,
            nodeFlag = if (useActiveName) null else node?.flagEmoji,
            nodeName = if (useActiveName) activeRuntimeName else node?.name,
            latencyMs = node?.latencyMs,
            lastError = VpnRuntimeState.lastError.value,
        )

        val views = RemoteViews(appCtx.packageName, R.layout.widget_vpn_2x1).apply {
            setTextViewText(R.id.widget_server_title, model.serverTitle)
            setTextViewText(R.id.widget_status_text, model.statusText)
            val btnBg = when (model.state) {
                WidgetVisualState.IDLE -> R.drawable.widget_btn_idle
                WidgetVisualState.CONNECTING -> R.drawable.widget_btn_connecting
                WidgetVisualState.CONNECTED -> R.drawable.widget_btn_connected
                WidgetVisualState.ERROR -> R.drawable.widget_btn_error
            }
            try {
                setInt(R.id.widget_power_btn, "setBackgroundResource", btnBg)
            } catch (t: Throwable) {
                val msg = "[Widget] setBackgroundResource failed (status=$runtimeStatus, state=${model.state}): ${t::class.java.simpleName}: ${t.message}"
                Log.w(TAG, msg, t)
                runCatching { VpnRuntimeState.appendLog(msg, LogSource.APP) }
            }

            try {
                val openAppIntent = Intent(appCtx, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val openAppPending = PendingIntent.getActivity(
                    appCtx,
                    2001,
                    openAppIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                setOnClickPendingIntent(R.id.widget_left_area, openAppPending)

                val toggleIntent = Intent(appCtx, VpnWidgetActionReceiver::class.java).apply {
                    action = VpnWidgetProvider.ACTION_TOGGLE_VPN
                }
                val togglePending = PendingIntent.getBroadcast(
                    appCtx,
                    2002,
                    toggleIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                setOnClickPendingIntent(R.id.widget_power_btn, togglePending)
            } catch (t: Throwable) {
                val msg = "[Widget] PendingIntent bind failed (status=$runtimeStatus): ${t::class.java.simpleName}: ${t.message}"
                Log.e(TAG, msg, t)
                runCatching { VpnRuntimeState.appendLog(msg, LogSource.APP) }
            }
        }
        try {
            manager.updateAppWidget(ids, views)
        } catch (t: Throwable) {
            val msg = "[Widget] updateAppWidget failed (status=$runtimeStatus, nodeId=$activeRuntimeNodeId): ${t::class.java.simpleName}: ${t.message}"
            Log.e(TAG, msg, t)
            runCatching { VpnRuntimeState.appendLog(msg, LogSource.APP) }
        }
    }
}

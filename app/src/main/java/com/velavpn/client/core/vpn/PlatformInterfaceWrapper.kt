package com.velavpn.client.core.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.velavpn.client.data.prefs.SplitTunnelMode
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/**
 * Bridges Android VpnService.Builder & socket protection to io.nekohasekai.libbox.PlatformInterface.
 * Verified against libbox-android 2.1.6.
 */
class PlatformInterfaceWrapper(
    private val vpnService: VpnService,
    private val context: Context,
    private val splitMode: SplitTunnelMode,
    private val splitPackages: Set<String>,
) : PlatformInterface {

    @Volatile
    private var activeTunPfd: ParcelFileDescriptor? = null
    @Volatile
    private var interfaceCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var trackedNetworkHandle: Long = -1L

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!vpnService.protect(fd)) {
            VpnRuntimeState.appendLog("VpnService.protect($fd) returned false", LogSource.SING_BOX)
        }
    }

    override fun openTun(options: TunOptions): Int {
        val builder = vpnService.Builder()
            .setSession("Vela")
            .setMtu(options.mtu.takeIf { it > 0 } ?: 1400)
            .setUnderlyingNetworks(null)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val inet4Addr = options.inet4Address
        while (inet4Addr.hasNext()) {
            val prefix = inet4Addr.next()
            builder.addAddress(prefix.address(), prefix.prefix())
        }

        val r6 = if (options.autoRoute) options.inet6RouteAddress else null
        val hasIpv6Routes = r6?.hasNext() == true
        if (hasIpv6Routes) {
            val inet6Addr = options.inet6Address
            while (inet6Addr.hasNext()) {
                val prefix = inet6Addr.next()
                builder.addAddress(prefix.address(), prefix.prefix())
            }
        } else if (options.autoRoute) {
            // Trap IPv6 in IPv4-only mode so Android cannot leak IPv6 past the VPN.
            builder.addAddress("fdfe:dcba:9876::1", 126)
        }

        if (options.autoRoute) {
            val dnsServer = runCatching { options.dnsServerAddress?.value }.getOrNull()
            if (!dnsServer.isNullOrBlank()) {
                builder.addDnsServer(dnsServer)
            } else {
                builder.addDnsServer("1.1.1.1")
                builder.addDnsServer("8.8.8.8")
            }

            val r4 = options.inet4RouteAddress
            if (r4.hasNext()) {
                while (r4.hasNext()) {
                    val p = r4.next()
                    builder.addRoute(p.address(), p.prefix())
                }
            } else {
                builder.addRoute("0.0.0.0", 0)
            }

            if (r6 != null && hasIpv6Routes) {
                while (r6.hasNext()) {
                    val p = r6.next()
                    builder.addRoute(p.address(), p.prefix())
                }
            } else {
                builder.addRoute("::", 0)
            }
        }

        val cleanPackages = splitPackages.filter { it.isNotBlank() && it != context.packageName }.toSet()
        var allowedApplied = false
        if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED && cleanPackages.isNotEmpty()) {
            // In allow-list mode Android routes only allowed apps; omitting context.packageName prevents loops.
            var addedCount = 0
            for (pkg in cleanPackages) {
                if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) {
                    addedCount++
                }
            }
            allowedApplied = addedCount > 0
            if (!allowedApplied) {
                VpnRuntimeState.appendLog(
                    "SplitTunnelMode.INCLUDE_ONLY_SELECTED: none of ${cleanPackages.size} selected apps installed; falling back to excluding Vela only",
                    LogSource.SING_BOX,
                )
            }
        } else if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED) {
            VpnRuntimeState.appendLog(
                "SplitTunnelMode.INCLUDE_ONLY_SELECTED has no selected apps; falling back to excluding Vela only",
                LogSource.SING_BOX,
            )
        }
        if (!allowedApplied) {
            runCatching { builder.addDisallowedApplication(context.packageName) }
            if (splitMode != SplitTunnelMode.INCLUDE_ONLY_SELECTED) {
                for (pkg in cleanPackages) {
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
                val excludePkgs = options.excludePackage
                while (excludePkgs.hasNext()) {
                    val pkg = excludePkgs.next()
                    if (pkg.isNotBlank() && pkg != context.packageName) {
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
            }
        }

        val pfd = builder.establish()
            ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
        activeTunPfd = pfd
        VpnRuntimeState.appendLog("TUN open fd=${pfd.fd}, mode=$splitMode, apps=${cleanPackages.size}", LogSource.SING_BOX)
        return pfd.fd
    }

    fun closeTunDescriptor() {
        unregisterInterfaceCallback()
        runCatching { activeTunPfd?.close() }
        activeTunPfd = null
    }

    override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner {
        val owner = ConnectionOwner()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return owner
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return owner
        val uid = runCatching {
            cm.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(InetAddress.getByName(sourceAddress), sourcePort),
                InetSocketAddress(InetAddress.getByName(destinationAddress), destinationPort),
            )
        }.getOrDefault(-1)
        if (uid >= 0) {
            owner.userId = uid
            owner.androidPackageName = context.packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
        }
        return owner
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        unregisterInterfaceCallback()
        val activeNetwork: Network? = cm.activeNetwork
        val activeCaps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val activeNotVpn = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != false
        if (activeNetwork != null && activeNotVpn) {
            reportDefaultInterface(cm, activeNetwork, cm.getLinkProperties(activeNetwork), listener)
            trackedNetworkHandle = activeNetwork.networkHandle
        } else {
            trackedNetworkHandle = -1L
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!shouldReportNetwork(cm, network)) return
                trackedNetworkHandle = network.networkHandle
                reportDefaultInterface(cm, network, cm.getLinkProperties(network), listener)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (!shouldReportNetwork(cm, network)) return
                trackedNetworkHandle = network.networkHandle
                reportDefaultInterface(cm, network, linkProperties, listener)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val active = cm.activeNetwork
                val activeIsNotVpn = active?.let {
                    cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                } == true
                if (!isTargetDefaultNetwork(
                        eventHandle = network.networkHandle,
                        activeHandle = active?.networkHandle,
                        isNotVpn = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                        activeIsNotVpn = activeIsNotVpn,
                    )
                ) {
                    return
                }
                trackedNetworkHandle = network.networkHandle
                reportDefaultInterface(cm, network, cm.getLinkProperties(network), listener)
            }

            override fun onLost(network: Network) {
                if (network.networkHandle == trackedNetworkHandle) {
                    val fallback = cm.activeNetwork
                    val fallbackCaps = fallback?.let { cm.getNetworkCapabilities(it) }
                    val fallbackNotVpn = fallbackCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != false
                    if (fallback != null && fallback.networkHandle != network.networkHandle && fallbackNotVpn) {
                        trackedNetworkHandle = fallback.networkHandle
                        reportDefaultInterface(cm, fallback, cm.getLinkProperties(fallback), listener)
                    } else {
                        trackedNetworkHandle = -1L
                        runCatching { listener.updateDefaultInterface("", 0, false, false) }
                    }
                }
            }
        }
        interfaceCallback = callback
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                cm.registerNetworkCallback(request, callback)
            }
        }.onFailure { err ->
            interfaceCallback = null
            VpnRuntimeState.appendLog("DefaultInterfaceMonitor register warning: ${err.message}", LogSource.SING_BOX)
        }
    }

    private fun shouldReportNetwork(cm: ConnectivityManager, network: Network): Boolean {
        val caps = cm.getNetworkCapabilities(network)
        val isNotVpn = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != false
        val active = cm.activeNetwork
        val activeIsNotVpn = active?.let {
            cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        return isTargetDefaultNetwork(
            eventHandle = network.networkHandle,
            activeHandle = active?.networkHandle,
            isNotVpn = isNotVpn,
            activeIsNotVpn = activeIsNotVpn,
        )
    }

    companion object {
        internal fun isTargetDefaultNetwork(
            eventHandle: Long,
            activeHandle: Long?,
            isNotVpn: Boolean,
            activeIsNotVpn: Boolean = true,
        ): Boolean {
            if (!isNotVpn) return false
            // If cm.activeNetwork currently points to a VPN network (without NOT_VPN),
            // do not drop physical network callbacks from registerDefaultNetworkCallback.
            if (activeHandle == null || !activeIsNotVpn) return true
            return eventHandle == activeHandle
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        unregisterInterfaceCallback()
    }

    private fun unregisterInterfaceCallback() {
        val cb = interfaceCallback ?: return
        interfaceCallback = null
        trackedNetworkHandle = -1L
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun reportDefaultInterface(
        cm: ConnectivityManager,
        network: Network?,
        lp: LinkProperties?,
        listener: InterfaceUpdateListener,
    ) {
        val ifaceName = lp?.interfaceName.orEmpty()
        if (ifaceName.isEmpty()) return
        val index = runCatching { NetworkInterface.getByName(ifaceName)?.index ?: 0 }.getOrDefault(0)
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val isExpensive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
        runCatching { listener.updateDefaultInterface(ifaceName, index, isExpensive, false) }
    }

    /**
     * Intentionally returns an empty iterator.
     *
     * sing-box uses `getInterfaces()` for `auto_detect_interface` enumeration and
     * interface-bound outbound rules (`bind_interface`). Vela delegates default
     * physical interface tracking to [startDefaultInterfaceMonitor] using
     * `ConnectivityManager.registerDefaultNetworkCallback`, which handles Wi-Fi/LTE
     * handoffs without exposing the full device interface inventory or relying on
     * `NetworkInterface.getNetworkInterfaces()` inside the VPN service.
     */
    override fun getInterfaces(): NetworkInterfaceIterator {
        return object : NetworkInterfaceIterator {
            override fun hasNext(): Boolean = false
            override fun next(): io.nekohasekai.libbox.NetworkInterface {
                throw NoSuchElementException()
            }
        }
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    /**
     * No-op by design.
     *
     * sing-box calls `clearDNSCache()` on network transitions or reload to flush
     * platform-level DNS caches. Android does not provide a public API for an app
     * to flush `netd`'s system DNS cache, and `java.net.InetAddress`'s internal
     * cache must not be accessed via non-SDK reflection on Android 9+. sing-box
     * flushes its own internal resolver cache on `commandServer.resetNetwork()`.
     */
    override fun clearDNSCache() = Unit

    /**
     * Intentionally returns `null`.
     *
     * sing-box uses `readWIFIState()` solely for `wifi_ssid` / `wifi_bssid` routing
     * rules. Reading SSID/BSSID on Android 8.1+ requires `ACCESS_FINE_LOCATION`
     * (and location services enabled), which Vela deliberately does not request.
     * If SSID-based routing is added later, request location permission first and
     * query `WifiManager` / `ConnectivityManager.NetworkCapabilities.transportInfo`.
     */
    override fun readWIFIState(): WIFIState? = null

    override fun localDNSTransport(): LocalDNSTransport? = null

    /**
     * Intentionally returns an empty iterator.
     *
     * sing-box uses `systemCertificates()` to supplement embedded root CAs with
     * user-installed/OEM certificates from `AndroidCAStore` (for example, corporate
     * TLS proxies). Vela relies on standard bundled Mozilla/Go root certificates so
     * untrusted user-installed CAs cannot silently intercept VPN control traffic.
     * Populate from `KeyStore.getInstance("AndroidCAStore")` only if an explicit
     * user toggle for system trust is introduced.
     */
    override fun systemCertificates(): StringIterator {
        return object : StringIterator {
            override fun len(): Int = 0
            override fun hasNext(): Boolean = false
            override fun next(): String = ""
        }
    }

    override fun sendNotification(notification: Notification) {
        VpnRuntimeState.appendLog("${notification.title}: ${notification.body}", LogSource.SING_BOX)
    }
}

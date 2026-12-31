package com.velavpn.client.core.vpn

import android.content.Context
import android.content.pm.PackageManager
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
    private val context: Context,
    private val splitMode: SplitTunnelMode,
    private val splitPackages: Set<String>,
    private val vpnService: VpnService? = null,
    private val hostBridge: IVpnHostBridge? = null,
) : PlatformInterface {

    @Volatile
    private var activeTunPfd: ParcelFileDescriptor? = null
    @Volatile
    private var interfaceCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var trackedNetworkHandle: Long = -1L

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (fd < 0) return
        val host = hostBridge
        val protected = if (host != null) {
            runCatching {
                // Use fromFd() (dup), never adoptFd(), so Go keeps ownership of its socket fd.
                ParcelFileDescriptor.fromFd(fd).use { pfd ->
                    host.protectSocket(pfd)
                }
            }.onFailure { err ->
                VpnRuntimeState.appendLog(
                    "protectSocket IPC warning for fd=$fd: ${err::class.java.simpleName}: ${err.message}",
                    LogSource.SING_BOX,
                )
            }.getOrDefault(false)
        } else {
            vpnService?.protect(fd) ?: false
        }
        if (!protected) {
            VpnRuntimeState.appendLog("VpnService.protect($fd) returned false", LogSource.SING_BOX)
        }
    }

    override fun openTun(options: TunOptions): Int {
        val inet4Addresses = mutableListOf<String>()
        val inet4Addr = options.inet4Address
        while (inet4Addr.hasNext()) {
            val prefix = inet4Addr.next()
            inet4Addresses.add("${prefix.address()}/${prefix.prefix()}")
        }

        val inet6Addresses = mutableListOf<String>()
        val inet4Routes = mutableListOf<String>()
        val inet6Routes = mutableListOf<String>()
        val dnsServers = mutableListOf<String>()

        val r6 = if (options.autoRoute) options.inet6RouteAddress else null
        val hasIpv6Routes = r6?.hasNext() == true
        if (hasIpv6Routes) {
            val inet6Addr = options.inet6Address
            while (inet6Addr.hasNext()) {
                val prefix = inet6Addr.next()
                inet6Addresses.add("${prefix.address()}/${prefix.prefix()}")
            }
        }

        if (options.autoRoute) {
            val dnsServer = runCatching { options.dnsServerAddress?.value }.getOrNull()
            if (!dnsServer.isNullOrBlank()) {
                dnsServers.add(dnsServer)
            } else {
                dnsServers.add("1.1.1.1")
                dnsServers.add("8.8.8.8")
            }

            val r4 = options.inet4RouteAddress
            if (r4.hasNext()) {
                while (r4.hasNext()) {
                    val p = r4.next()
                    inet4Routes.add("${p.address()}/${p.prefix()}")
                }
            } else {
                inet4Routes.add("0.0.0.0/0")
            }

            if (r6 != null && hasIpv6Routes) {
                while (r6.hasNext()) {
                    val p = r6.next()
                    inet6Routes.add("${p.address()}/${p.prefix()}")
                }
            }
        }

        val extraExcludes = mutableListOf<String>()
        val excludePkgs = options.excludePackage
        while (excludePkgs.hasNext()) {
            val pkg = excludePkgs.next()
            if (pkg.isNotBlank() && pkg != context.packageName) {
                extraExcludes.add(pkg)
            }
        }

        val spec = TunConfigSpec(
            sessionName = "Vela",
            mtu = options.mtu.takeIf { it > 0 } ?: 1400,
            autoRoute = options.autoRoute,
            inet4Addresses = inet4Addresses,
            inet6Addresses = inet6Addresses,
            inet4Routes = inet4Routes,
            inet6Routes = inet6Routes,
            dnsServers = dnsServers,
            splitMode = splitMode.name,
            splitPackages = splitPackages.filter { it.isNotBlank() && it != context.packageName },
            extraExcludePackages = extraExcludes,
            blockIpv6InIpv4Mode = options.autoRoute && !hasIpv6Routes,
        )

        val pfd = hostBridge?.openTun(spec)
            ?: vpnService?.let { svc ->
                establishFromSpec(
                    vpnService = svc,
                    spec = spec,
                    isLockdownEnabled = AlwaysOnVpnPolicy.isLockdownEnabledCompat(svc),
                )
            }
            ?: throw IllegalStateException("VpnService.Builder.establish() returned null")

        val prevPfd = activeTunPfd
        activeTunPfd = pfd
        if (prevPfd != null && prevPfd !== pfd) {
            runCatching { prevPfd.close() }
        }
        VpnRuntimeState.appendLog(
            "TUN open fd=${pfd.fd}, mode=$splitMode, apps=${spec.splitPackages.size}",
            LogSource.SING_BOX,
        )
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
        const val INCLUDE_ONLY_EMPTY_ERROR =
            "Режим \"Только выбранные приложения\": ни одно из выбранных приложений не найдено на устройстве. Обновите список в настройках Split Tunneling."

        class SplitTunnelConfigurationException(message: String) : IllegalStateException(message)

        internal fun applySplitTunnelPolicy(
            splitMode: SplitTunnelMode,
            splitPackages: Collection<String>,
            extraExcludePackages: Collection<String>,
            ownPackageName: String,
            addAllowed: (String) -> Unit,
            addDisallowed: (String) -> Boolean,
            log: (String) -> Unit,
        ) {
            if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED) {
                val unique = LinkedHashSet<String>()
                var skippedSelf = false
                for (raw in splitPackages) {
                    val pkg = raw.trim()
                    if (pkg.isEmpty()) continue
                    if (pkg == ownPackageName) {
                        skippedSelf = true
                        continue
                    }
                    unique.add(pkg)
                }
                if (skippedSelf) {
                    log("SplitTunnelMode.INCLUDE_ONLY_SELECTED: skipping own package $ownPackageName")
                }
                if (unique.isEmpty()) {
                    log("SplitTunnelMode.INCLUDE_ONLY_SELECTED: empty selected package list; aborting TUN establish (fail-closed)")
                    throw SplitTunnelConfigurationException(INCLUDE_ONLY_EMPTY_ERROR)
                }
                var addedCount = 0
                val missing = mutableListOf<String>()
                for (pkg in unique) {
                    try {
                        addAllowed(pkg)
                        addedCount++
                    } catch (_: PackageManager.NameNotFoundException) {
                        missing.add(pkg)
                    } catch (e: IllegalArgumentException) {
                        missing.add(pkg)
                        log("SplitTunnelMode.INCLUDE_ONLY_SELECTED: rejected package $pkg (${e.message})")
                    } catch (e: SecurityException) {
                        missing.add(pkg)
                        log("SplitTunnelMode.INCLUDE_ONLY_SELECTED: security error for package $pkg (${e.message})")
                    }
                }
                if (addedCount == 0) {
                    log("SplitTunnelMode.INCLUDE_ONLY_SELECTED: none of ${unique.size} selected apps could be added; aborting TUN establish (fail-closed)")
                    throw SplitTunnelConfigurationException(INCLUDE_ONLY_EMPTY_ERROR)
                }
                if (missing.isNotEmpty()) {
                    log("SplitTunnelMode.INCLUDE_ONLY_SELECTED: applied $addedCount/${unique.size} apps; skipped missing/unavailable: ${missing.joinToString(", ")}")
                }
                return
            }

            addDisallowed(ownPackageName)
            val cleanExclude = splitPackages.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != ownPackageName }
                .toSet()
            for (pkg in cleanExclude) {
                addDisallowed(pkg)
            }
            for (raw in extraExcludePackages) {
                val pkg = raw.trim()
                if (pkg.isNotEmpty() && pkg != ownPackageName) {
                    addDisallowed(pkg)
                }
            }
        }

        fun establishFromSpec(
            vpnService: VpnService,
            spec: TunConfigSpec,
            isLockdownEnabled: Boolean,
        ): ParcelFileDescriptor? {
            val builder = vpnService.Builder()
                .setSession(spec.sessionName.ifBlank { "Vela" })
                .setMtu(spec.mtu.takeIf { it > 0 } ?: 1400)
                .setUnderlyingNetworks(null)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }

            spec.inet4Addresses.forEach { cidr ->
                TunConfigSpec.parseCidr(cidr)?.let { (addr, prefix) ->
                    builder.addAddress(addr, prefix)
                }
            }

            if (spec.inet6Addresses.isNotEmpty()) {
                spec.inet6Addresses.forEach { cidr ->
                    TunConfigSpec.parseCidr(cidr)?.let { (addr, prefix) ->
                        builder.addAddress(addr, prefix)
                    }
                }
            } else if (spec.blockIpv6InIpv4Mode) {
                builder.addAddress("fdfe:dcba:9876::1", 126)
            }

            if (spec.autoRoute) {
                if (spec.dnsServers.isNotEmpty()) {
                    spec.dnsServers.forEach { dns ->
                        if (dns.isNotBlank()) builder.addDnsServer(dns)
                    }
                } else {
                    builder.addDnsServer("1.1.1.1")
                    builder.addDnsServer("8.8.8.8")
                }

                if (spec.inet4Routes.isNotEmpty()) {
                    spec.inet4Routes.forEach { cidr ->
                        TunConfigSpec.parseCidr(cidr)?.let { (addr, prefix) ->
                            builder.addRoute(addr, prefix)
                        }
                    }
                } else {
                    builder.addRoute("0.0.0.0", 0)
                }

                if (spec.inet6Routes.isNotEmpty()) {
                    spec.inet6Routes.forEach { cidr ->
                        TunConfigSpec.parseCidr(cidr)?.let { (addr, prefix) ->
                            builder.addRoute(addr, prefix)
                        }
                    }
                } else if (spec.blockIpv6InIpv4Mode) {
                    builder.addRoute("::", 0)
                }
            }

            val ownPkg = vpnService.packageName
            val splitMode = runCatching { SplitTunnelMode.valueOf(spec.splitMode) }
                .getOrDefault(SplitTunnelMode.EXCLUDE_SELECTED)
            applySplitTunnelPolicy(
                splitMode = splitMode,
                splitPackages = spec.splitPackages,
                extraExcludePackages = spec.extraExcludePackages,
                ownPackageName = ownPkg,
                addAllowed = { pkg -> builder.addAllowedApplication(pkg) },
                addDisallowed = { pkg ->
                    AlwaysOnVpnPolicy.applyDisallowedPackageSafely(
                        builder = builder,
                        packageName = pkg,
                        isLockdownEnabled = isLockdownEnabled,
                        log = { msg -> VpnRuntimeState.appendLog(msg, LogSource.SING_BOX) },
                    )
                },
                log = { msg -> VpnRuntimeState.appendLog(msg, LogSource.SING_BOX) },
            )

            return runCatching { builder.establish() }.onFailure { err ->
                VpnRuntimeState.appendLog("VpnService.Builder.establish error: ${err.message}", LogSource.APP)
            }.getOrNull()
        }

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

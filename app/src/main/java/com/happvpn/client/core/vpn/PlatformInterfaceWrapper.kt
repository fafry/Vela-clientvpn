package com.happvpn.client.core.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.happvpn.client.data.prefs.SplitTunnelMode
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
        if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED && cleanPackages.isEmpty()) {
            VpnRuntimeState.appendLog(
                "SplitTunnelMode.INCLUDE_ONLY_SELECTED has no selected apps; falling back to excluding Vela only",
                LogSource.SING_BOX,
            )
        }
        if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED && cleanPackages.isNotEmpty()) {
            // In allow-list mode Android routes only allowed apps; omitting context.packageName prevents loops.
            for (pkg in cleanPackages) {
                runCatching { builder.addAllowedApplication(pkg) }
            }
        } else {
            runCatching { builder.addDisallowedApplication(context.packageName) }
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
        reportDefaultInterface(cm, activeNetwork, cm.getLinkProperties(activeNetwork), listener)
        trackedNetworkHandle = activeNetwork?.networkHandle ?: -1L

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trackedNetworkHandle = network.networkHandle
                reportDefaultInterface(cm, network, cm.getLinkProperties(network), listener)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                trackedNetworkHandle = network.networkHandle
                reportDefaultInterface(cm, network, linkProperties, listener)
            }

            override fun onLost(network: Network) {
                if (network.networkHandle == trackedNetworkHandle) {
                    val fallback = cm.activeNetwork
                    if (fallback != null && fallback.networkHandle != network.networkHandle) {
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
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onFailure { err ->
                interfaceCallback = null
                VpnRuntimeState.appendLog("DefaultInterfaceMonitor register warning: ${err.message}", LogSource.SING_BOX)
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

    override fun clearDNSCache() = Unit

    override fun readWIFIState(): WIFIState? = null

    override fun localDNSTransport(): LocalDNSTransport? = null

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

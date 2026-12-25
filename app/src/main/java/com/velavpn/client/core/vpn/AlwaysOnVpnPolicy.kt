package com.velavpn.client.core.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.UserManager
import android.provider.Settings

enum class ColdStartDecision {
    DEFER_LOCKED,
    START_CHAIN,
    START_NODE,
    BLACKHOLE_NO_SERVER,
    NOTIFY_AND_STOP_NO_SERVER,
}

/**
 * Pure policy helpers for Android system Always-On VPN, Lockdown mode,
 * and boot-time auto-start so unit tests can cover every edge case without Robolectric.
 */
object AlwaysOnVpnPolicy {

    const val OPT_CONFIG_FILE = "opt_config_file"
    const val OPT_SPLIT_MODE = "opt_split_mode"
    const val OPT_SPLIT_PACKAGES = "opt_split_packages"
    const val OPT_PROXY_ONLY = "opt_proxy_only"
    const val OPT_IP_TYPE = "opt_ip_type"
    const val OPT_MTU = "opt_mtu"
    const val OPT_TUN_ADDRESS = "opt_tun_address"
    const val OPT_VELA_TUN_STACK = "opt_vela_tun_stack"
    const val OPT_BLOCK_IPV6 = "opt_block_ipv6"
    const val OPT_AMNEZIA_WG = "opt_amnezia_wg"
    const val OPT_AWG_DNS = "opt_awg_dns"
    const val OPT_SOCKS_PORT = "opt_socks_port"
    const val OPT_SOCKS_USERNAME = "opt_socks_username"
    const val OPT_SOCKS_PASSWORD = "opt_socks_password"

    const val ENGINE_KIND_VELA_TUN = "VELA_TUN"
    const val ENGINE_KIND_AMNEZIA_WG = "AMNEZIA_WG"
    const val ENGINE_KIND_SING_BOX = "SING_BOX"

    const val MAX_INLINE_CONFIG_BYTES = 256 * 1024

    fun planColdStart(
        isUserUnlocked: Boolean,
        hasActiveChain: Boolean,
        hasAnyNode: Boolean,
        isLockdownEnabled: Boolean,
    ): ColdStartDecision {
        if (!isUserUnlocked) return ColdStartDecision.DEFER_LOCKED
        if (hasActiveChain) return ColdStartDecision.START_CHAIN
        if (hasAnyNode) return ColdStartDecision.START_NODE
        return if (isLockdownEnabled) {
            ColdStartDecision.BLACKHOLE_NO_SERVER
        } else {
            ColdStartDecision.NOTIFY_AND_STOP_NO_SERVER
        }
    }

    fun shouldAutoStartOnBoot(
        action: String?,
        autoStartOnBoot: Boolean,
        isUserUnlocked: Boolean,
        vpnPermissionPrepared: Boolean,
        isServiceAlreadyRunning: Boolean,
    ): Boolean {
        val allowedAction = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        return allowedAction &&
            autoStartOnBoot &&
            isUserUnlocked &&
            vpnPermissionPrepared &&
            !isServiceAlreadyRunning
    }

    fun isUserUnlockedCompat(context: Context): Boolean {
        return runCatching {
            val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
            um?.isUserUnlocked ?: true
        }.getOrDefault(true)
    }

    fun isAlwaysOnCompat(service: VpnService): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { service.isAlwaysOn }.getOrDefault(false)
        } else {
            false
        }
    }

    fun isLockdownEnabledCompat(service: VpnService): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { service.isLockdownEnabled }.getOrDefault(false)
        } else {
            false
        }
    }

    fun applyDisallowedPackageSafely(
        builder: VpnService.Builder,
        packageName: String,
        isLockdownEnabled: Boolean,
        log: (String) -> Unit,
    ): Boolean {
        return try {
            builder.addDisallowedApplication(packageName)
            true
        } catch (t: Throwable) {
            if (isLockdownEnabled) {
                log("Lockdown mode active: addDisallowedApplication($packageName) ignored (${t::class.java.simpleName}: ${t.message})")
            } else {
                log("addDisallowedApplication($packageName) failed: ${t::class.java.simpleName}: ${t.message}")
            }
            false
        }
    }

    fun openSystemVpnSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_VPN_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}

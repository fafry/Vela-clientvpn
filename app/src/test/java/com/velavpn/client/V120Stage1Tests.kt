package com.velavpn.client

import android.content.Intent
import com.velavpn.client.core.vpn.AlwaysOnVpnPolicy
import com.velavpn.client.core.vpn.ColdStartDecision
import com.velavpn.client.core.vpn.KillSwitchPolicy
import com.velavpn.client.core.vpn.TunConfigSpec
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class V120Stage1Tests {

    private val json = Json { ignoreUnknownKeys = true }

    // ── Cold-start Always-On planning ─────────────────────────────────────────

    @Test
    fun coldStartDefersWhenUserStorageLocked() {
        val decision = AlwaysOnVpnPolicy.planColdStart(
            isUserUnlocked = false,
            hasActiveChain = true,
            hasAnyNode = true,
            isLockdownEnabled = true,
        )
        assertEquals(ColdStartDecision.DEFER_LOCKED, decision)
    }

    @Test
    fun coldStartPrefersActiveChainOverSingleNode() {
        val decision = AlwaysOnVpnPolicy.planColdStart(
            isUserUnlocked = true,
            hasActiveChain = true,
            hasAnyNode = true,
            isLockdownEnabled = false,
        )
        assertEquals(ColdStartDecision.START_CHAIN, decision)
    }

    @Test
    fun coldStartSelectsNodeWhenNoActiveChain() {
        val decision = AlwaysOnVpnPolicy.planColdStart(
            isUserUnlocked = true,
            hasActiveChain = false,
            hasAnyNode = true,
            isLockdownEnabled = false,
        )
        assertEquals(ColdStartDecision.START_NODE, decision)
    }

    @Test
    fun coldStartNoServerEntersBlackholeInLockdownAndStopsOtherwise() {
        assertEquals(
            ColdStartDecision.BLACKHOLE_NO_SERVER,
            AlwaysOnVpnPolicy.planColdStart(
                isUserUnlocked = true,
                hasActiveChain = false,
                hasAnyNode = false,
                isLockdownEnabled = true,
            ),
        )
        assertEquals(
            ColdStartDecision.NOTIFY_AND_STOP_NO_SERVER,
            AlwaysOnVpnPolicy.planColdStart(
                isUserUnlocked = true,
                hasActiveChain = false,
                hasAnyNode = false,
                isLockdownEnabled = false,
            ),
        )
    }

    // ── Kill Switch + Lockdown & VpnIpcBridge flags ───────────────────────────

    @Test
    fun killSwitchAndLockdownStateTransitionsAndIpcSerialization() {
        assertEquals(
            VpnStatus.RECONNECTING_BLOCKED,
            KillSwitchPolicy.nextStatusOnError(
                killSwitchEnabled = true,
                explicitlyStopped = false,
                explicitlyPaused = false,
            ),
        )
        assertEquals(
            VpnStatus.ERROR,
            KillSwitchPolicy.nextStatusOnError(
                killSwitchEnabled = false,
                explicitlyStopped = false,
                explicitlyPaused = false,
            ),
        )
        assertEquals(
            VpnStatus.DISCONNECTED,
            KillSwitchPolicy.nextStatusOnExplicitStop(),
        )

        val persisted = VpnIpcBridge.PersistedRuntimeState(
            status = VpnStatus.RECONNECTING_BLOCKED.name,
            nodeId = 42L,
            nodeName = "DE Frankfurt",
            coreType = "XRAY",
            error = "Engine crashed",
            isKillSwitchBlocking = true,
            isAlwaysOn = true,
            isLockdownEnabled = true,
            updatedAtMs = 1_700_000_000_000L,
        )
        val encoded = json.encodeToString(persisted)
        val decoded = json.decodeFromString<VpnIpcBridge.PersistedRuntimeState>(encoded)
        assertTrue(decoded.isAlwaysOn)
        assertTrue(decoded.isLockdownEnabled)
        assertTrue(decoded.isKillSwitchBlocking)
        assertEquals(VpnStatus.RECONNECTING_BLOCKED.name, decoded.status)

        VpnRuntimeState.updateSystemVpnFlags(alwaysOn = true, lockdownEnabled = true)
        assertTrue(VpnRuntimeState.isAlwaysOn.value)
        assertTrue(VpnRuntimeState.isLockdownEnabled.value)
        VpnRuntimeState.updateSystemVpnFlags(alwaysOn = false, lockdownEnabled = false)
        assertFalse(VpnRuntimeState.isAlwaysOn.value)
        assertFalse(VpnRuntimeState.isLockdownEnabled.value)
    }

    // ── BootCompletedReceiver policy ──────────────────────────────────────────

    @Test
    fun bootReceiverPolicyValidatesAllPreconditions() {
        assertTrue(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = Intent.ACTION_BOOT_COMPLETED,
                autoStartOnBoot = true,
                isUserUnlocked = true,
                vpnPermissionPrepared = true,
                isServiceAlreadyRunning = false,
            ),
        )
        assertTrue(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                autoStartOnBoot = true,
                isUserUnlocked = true,
                vpnPermissionPrepared = true,
                isServiceAlreadyRunning = false,
            ),
        )
        assertFalse(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = "android.intent.action.OTHER",
                autoStartOnBoot = true,
                isUserUnlocked = true,
                vpnPermissionPrepared = true,
                isServiceAlreadyRunning = false,
            ),
        )
        assertFalse(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = Intent.ACTION_BOOT_COMPLETED,
                autoStartOnBoot = false,
                isUserUnlocked = true,
                vpnPermissionPrepared = true,
                isServiceAlreadyRunning = false,
            ),
        )
        assertFalse(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = Intent.ACTION_BOOT_COMPLETED,
                autoStartOnBoot = true,
                isUserUnlocked = false,
                vpnPermissionPrepared = true,
                isServiceAlreadyRunning = false,
            ),
        )
        assertFalse(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = Intent.ACTION_BOOT_COMPLETED,
                autoStartOnBoot = true,
                isUserUnlocked = true,
                vpnPermissionPrepared = false,
                isServiceAlreadyRunning = false,
            ),
        )
        assertFalse(
            AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                action = Intent.ACTION_BOOT_COMPLETED,
                autoStartOnBoot = true,
                isUserUnlocked = true,
                vpnPermissionPrepared = true,
                isServiceAlreadyRunning = true,
            ),
        )
    }

    // ── TunConfigSpec CIDR parsing ────────────────────────────────────────────

    @Test
    fun tunConfigSpecParsesIpv4AndIpv6CidrsSafely() {
        assertEquals("10.0.0.1" to 30, TunConfigSpec.parseCidr("10.0.0.1/30"))
        assertEquals("fdfe:dcba:9876::1" to 126, TunConfigSpec.parseCidr("fdfe:dcba:9876::1/126"))
        assertEquals("0.0.0.0" to 0, TunConfigSpec.parseCidr("0.0.0.0/0"))
        assertNull(TunConfigSpec.parseCidr("10.0.0.1"))
        assertNull(TunConfigSpec.parseCidr("10.0.0.1/33"))
        assertNull(TunConfigSpec.parseCidr("fdfe::1/129"))
        assertNull(TunConfigSpec.parseCidr("/24"))
    }

    // ── AndroidManifest architecture invariant ────────────────────────────────

    @Test
    fun manifestHasSingleAlwaysOnVpnServiceAndIsolatedWorkers() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
        assertNotNull("AndroidManifest.xml must be readable from test working dir", manifestFile)

        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(manifestFile!!)

        val androidNs = "http://schemas.android.com/apk/res/android"
        val services = doc.getElementsByTagName("service")
        val vpnServices = mutableListOf<Element>()
        val workersByName = mutableMapOf<String, Element>()

        for (i in 0 until services.length) {
            val svc = services.item(i) as Element
            val name = svc.getAttributeNS(androidNs, "name")
            val perm = svc.getAttributeNS(androidNs, "permission")
            if (perm == "android.permission.BIND_VPN_SERVICE") {
                vpnServices.add(svc)
            }
            if (name.endsWith("WorkerService")) {
                workersByName[name] = svc
            }
        }

        assertEquals("Exactly one VpnService must be declared", 1, vpnServices.size)
        val vpnSvc = vpnServices.single()
        assertEquals(".core.vpn.VelaVpnService", vpnSvc.getAttributeNS(androidNs, "name"))
        assertEquals(":vpn", vpnSvc.getAttributeNS(androidNs, "process"))
        assertEquals("false", vpnSvc.getAttributeNS(androidNs, "directBootAware"))

        val metas = vpnSvc.getElementsByTagName("meta-data")
        var alwaysOnValue: String? = null
        for (i in 0 until metas.length) {
            val m = metas.item(i) as Element
            if (m.getAttributeNS(androidNs, "name") == "android.net.VpnService.SUPPORTS_ALWAYS_ON") {
                alwaysOnValue = m.getAttributeNS(androidNs, "value")
            }
        }
        assertEquals("true", alwaysOnValue)

        val xrayWorker = workersByName[".core.vpn.XrayWorkerService"]
        val singBoxWorker = workersByName[".core.vpn.SingBoxWorkerService"]
        assertNotNull("XrayWorkerService must be declared", xrayWorker)
        assertNotNull("SingBoxWorkerService must be declared", singBoxWorker)

        assertEquals(":xray", xrayWorker!!.getAttributeNS(androidNs, "process"))
        assertEquals("false", xrayWorker.getAttributeNS(androidNs, "exported"))
        assertEquals("", xrayWorker.getAttributeNS(androidNs, "permission"))

        assertEquals(":singbox", singBoxWorker!!.getAttributeNS(androidNs, "process"))
        assertEquals("false", singBoxWorker.getAttributeNS(androidNs, "exported"))
        assertEquals("", singBoxWorker.getAttributeNS(androidNs, "permission"))

        assertTrue(
            "Xray and sing-box workers must run in distinct processes",
            xrayWorker.getAttributeNS(androidNs, "process") != singBoxWorker.getAttributeNS(androidNs, "process"),
        )
    }
}

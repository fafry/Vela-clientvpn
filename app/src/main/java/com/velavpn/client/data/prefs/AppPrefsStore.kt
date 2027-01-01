package com.velavpn.client.data.prefs

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.velavpn.client.core.routing.RoutingProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class RoutingPreset {
    ALL_VPN,
    BYPASS_LOCAL_AND_COUNTRY,
    ADBLOCK,
}

enum class SplitTunnelMode {
    EXCLUDE_SELECTED,
    INCLUDE_ONLY_SELECTED,
}

enum class PingMode(val label: String) {
    TCP("TCP Connect"),
    URL_TEST("Real-Delay"),
}

enum class ServerSortMode(val label: String) {
    SUBSCRIPTION_ORDER("По порядку подписки"),
    BY_PING("По пингу (сначала быстрые)"),
}

enum class TunnelMode(val label: String) {
    TUN_AND_PROXY("TUN + Proxy"),
    TUN_ONLY("Только TUN"),
    PROXY_ONLY("Только Proxy"),
}

enum class IpType(
    val label: String,
    val xrayQueryStrategy: String,
    val singBoxStrategy: String,
) {
    IPV4("IPv4", "UseIPv4", "ipv4_only"),
    IPV4_IPV6("IPv4 + IPv6", "UseIP", "prefer_ipv4"),
    IPV6("IPv6", "UseIPv6", "ipv6_only"),
}

enum class DnsMode {
    DOH,
    DOT,
}

enum class DnsPreset(
    val label: String,
    val singBoxUrl: String,
    val xrayUrl: String,
) {
    DEFAULT("По умолчанию", "", ""),
    CLOUDFLARE_DOH("Cloudflare DoH", "https://cloudflare-dns.com/dns-query", "https://cloudflare-dns.com/dns-query"),
    GOOGLE_DOH("Google DoH", "https://dns.google/dns-query", "https://dns.google/dns-query"),
    QUAD9_DOH("Quad9 DoH", "https://dns.quad9.net/dns-query", "https://dns.quad9.net/dns-query"),
    ADGUARD_DOH("AdGuard DoH", "https://dns.adguard-dns.com/dns-query", "https://dns.adguard-dns.com/dns-query"),
    CLOUDFLARE_DOQ("Cloudflare DoQ", "quic://dns.cloudflare.com:853", "https://cloudflare-dns.com/dns-query"),
    ADGUARD_DOQ("AdGuard DoQ", "quic://dns.adguard-dns.com:853", "https://dns.adguard-dns.com/dns-query"),
    CUSTOM("Свой URL", "", ""),
}

enum class CoreType(val label: String) {
    SING_BOX("sing-box"),
    XRAY("Xray"),
}

enum class CoreStrategy(val label: String) {
    AUTO("Auto"),
    PREFER_XRAY("Prefer Xray-core"),
    PREFER_SINGBOX("Prefer sing-box"),
}

enum class XrayTunEngine(val label: String, val subtitle: String) {
    VELA_TUN(
        label = "Vela TUN (Прямой, Go/gVisor)",
        subtitle = "Нативный движок Xray-core + sing-tun/gVisor без SOCKS5-прослойки",
    );

    companion object {
        /**
         * Normalizes any persisted or legacy engine identifier (e.g. `HEV_SOCKS5`,
         * `hev-socks5-tunnel`, `libv2ray`, `XRAY_HEV`) to [VELA_TUN].
         */
        fun normalize(raw: String?): XrayTunEngine = VELA_TUN
    }
}

enum class VelaTunStackMode(val label: String, val stackValue: String) {
    GVISOR("gVisor (Рек.)", "gvisor"),
    MIXED("Mixed (→ gVisor)", "mixed"),
    SYSTEM("System (→ gVisor)", "system"),
}

enum class GeoSource(
    val label: String,
    val geoipUrl: String,
    val geositeUrl: String,
) {
    RUNETFREEDOM(
        label = "runetfreedom (РФ)",
        geoipUrl = "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geoip.dat",
        geositeUrl = "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geosite.dat",
    ),
    LOYALSOLDIER(
        label = "Loyalsoldier",
        geoipUrl = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
        geositeUrl = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
    ),
    V2FLY(
        label = "v2fly",
        geoipUrl = "https://github.com/v2fly/geoip/releases/latest/download/geoip.dat",
        geositeUrl = "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat",
    ),
    CUSTOM(
        label = "Кастомный URL",
        geoipUrl = "",
        geositeUrl = "",
    ),
}

@Singleton
class AppPrefsStore @Inject constructor(
    @ApplicationContext private val appContext: Context,
) {
    private val hwidLock = Any()

    @Volatile
    var keystoreRecoveryRequired: Boolean = false
        private set

    @Volatile
    var keystoreErrorMessage: String? = null
        private set

    @Volatile
    var isUsingPlaintextFallback: Boolean = false
        private set

    @Volatile
    private var prefsBacking: SharedPreferences? = null

    private val prefs: SharedPreferences
        get() = prefsBacking ?: synchronized(this) {
            prefsBacking ?: createPrefsSafely(appContext).also { prefsBacking = it }
        }

    // Isolate high-frequency monthly traffic writes from :vpn into a dedicated file
    // so they never clobber EncryptedSharedPreferences edited by the UI process.
    private val trafficPrefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(TRAFFIC_PREFS_FILE_NAME, Context.MODE_PRIVATE)
    }

    private fun createEncryptedPrefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            PREFS_FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun backupCorruptedPrefsFile(context: Context) {
        runCatching {
            val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            val src = File(sharedPrefsDir, "$PREFS_FILE_NAME.xml")
            if (src.exists() && src.length() > 0L) {
                val bak = File(sharedPrefsDir, "$PREFS_FILE_NAME.bak.${System.currentTimeMillis()}.xml")
                src.copyTo(bak, overwrite = true)
            }
        }
    }

    private fun createPrefsSafely(context: Context): SharedPreferences {
        // 1. Normal attempt
        val failure: Throwable = try {
            keystoreRecoveryRequired = false
            keystoreErrorMessage = null
            isUsingPlaintextFallback = false
            return createEncryptedPrefs(context)
        } catch (e: GeneralSecurityException) {
            Log.w("AppPrefsStore", "Encrypted prefs security failure; preserving existing file", e)
            e
        } catch (e: IOException) {
            Log.w("AppPrefsStore", "Encrypted prefs IO failure; preserving existing file", e)
            e
        }

        // 2. Do NOT delete the encrypted file or Keystore key automatically on first failure.
        // Preserve a backup copy and expose recovery flag so the user can explicitly confirm reset.
        backupCorruptedPrefsFile(context)
        keystoreRecoveryRequired = true
        keystoreErrorMessage = failure.message ?: failure::class.java.simpleName
        isUsingPlaintextFallback = true
        return context.getSharedPreferences(
            "${PREFS_FILE_NAME}_fallback",
            Context.MODE_PRIVATE,
        )
    }

    /**
     * Called only after explicit user confirmation when [keystoreRecoveryRequired] is true.
     * Backs up and removes the unreadable encrypted prefs + master key entry, then re-initializes.
     */
    fun confirmResetEncryptedPrefs(): Boolean {
        backupCorruptedPrefsFile(appContext)
        runCatching { appContext.deleteSharedPreferences(PREFS_FILE_NAME) }
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            }
        }
        return try {
            synchronized(this) {
                prefsBacking = createEncryptedPrefs(appContext)
            }
            keystoreRecoveryRequired = false
            keystoreErrorMessage = null
            isUsingPlaintextFallback = false
            true
        } catch (t: Throwable) {
            Log.w("AppPrefsStore", "Encrypted prefs reset failed", t)
            keystoreRecoveryRequired = true
            keystoreErrorMessage = t.message ?: t::class.java.simpleName
            isUsingPlaintextFallback = true
            false
        }
    }

    fun getOrCreateHwid(): String {
        val existing = prefs.getString(KEY_HWID, null)
        if (!existing.isNullOrBlank()) return existing
        synchronized(hwidLock) {
            val rechecked = prefs.getString(KEY_HWID, null)
            if (!rechecked.isNullOrBlank()) return rechecked
            val seed = UUID.randomUUID().toString() + ":" + System.currentTimeMillis()
            val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
            val hwid = digest.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_HWID, hwid).apply()
            return hwid
        }
    }

    var userAgent: String
        get() = prefs.getString(KEY_USER_AGENT, DEFAULT_USER_AGENT) ?: DEFAULT_USER_AGENT
        set(value) = prefs.edit().putString(KEY_USER_AGENT, value.trim().ifBlank { DEFAULT_USER_AGENT }).apply()

    var sendDeviceHeaders: Boolean
        get() = prefs.getBoolean(KEY_SEND_HEADERS, true)
        set(value) = prefs.edit().putBoolean(KEY_SEND_HEADERS, value).apply()

    var autoUpdateOnStart: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE_START, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE_START, value).apply()

    var autoConnectOnStart: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CONNECT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CONNECT, value).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START_ON_BOOT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START_ON_BOOT, value).apply()

    var selectedNodeId: Long?
        get() = if (prefs.contains(KEY_SELECTED_NODE_ID)) {
            prefs.getLong(KEY_SELECTED_NODE_ID, -1L).takeIf { it > 0L }
        } else {
            null
        }
        set(value) {
            if (value == null) prefs.edit().remove(KEY_SELECTED_NODE_ID).apply()
            else prefs.edit().putLong(KEY_SELECTED_NODE_ID, value).apply()
        }

    var routingPreset: RoutingPreset
        get() = runCatching {
            RoutingPreset.valueOf(prefs.getString(KEY_ROUTING_PRESET, RoutingPreset.ALL_VPN.name)!!)
        }.getOrDefault(RoutingPreset.ALL_VPN)
        set(value) = prefs.edit().putString(KEY_ROUTING_PRESET, value.name).apply()

    var routingProfilesEnabled: Boolean
        get() = prefs.getBoolean(KEY_ROUTING_PROFILES_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ROUTING_PROFILES_ENABLED, value).apply()

    var bypassCountryCode: String
        get() = prefs.getString(KEY_BYPASS_COUNTRY, "ru") ?: "ru"
        set(value) = prefs.edit().putString(KEY_BYPASS_COUNTRY, value.trim().lowercase().ifBlank { "ru" }).apply()

    private val profilesJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    fun getRoutingProfiles(): List<RoutingProfile> {
        val raw = prefs.getString(KEY_ROUTING_PROFILES_JSON, null)?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        return runCatching {
            profilesJson.decodeFromString(ListSerializer(RoutingProfile.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun saveRoutingProfiles(profiles: List<RoutingProfile>) {
        val encoded = profilesJson.encodeToString(ListSerializer(RoutingProfile.serializer()), profiles)
        prefs.edit().putString(KEY_ROUTING_PROFILES_JSON, encoded).apply()
    }

    var activeRoutingProfileId: String
        get() = prefs.getString(KEY_ACTIVE_ROUTING_PROFILE_ID, RoutingProfile.DEFAULT_PROFILE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: RoutingProfile.DEFAULT_PROFILE_ID
        set(value) = prefs.edit().putString(
            KEY_ACTIVE_ROUTING_PROFILE_ID,
            value.trim().ifBlank { RoutingProfile.DEFAULT_PROFILE_ID },
        ).apply()

    var fakeIpEnabled: Boolean
        get() = prefs.getBoolean(KEY_FAKE_IP, false)
        set(value) = prefs.edit().putBoolean(KEY_FAKE_IP, value).apply()

    var dnsMode: DnsMode
        get() = runCatching {
            DnsMode.valueOf(prefs.getString(KEY_DNS_MODE, DnsMode.DOH.name)!!)
        }.getOrDefault(DnsMode.DOH)
        set(value) = prefs.edit().putString(KEY_DNS_MODE, value.name).apply()

    var dnsPreset: DnsPreset
        get() = runCatching {
            DnsPreset.valueOf(prefs.getString(KEY_DNS_PRESET, DnsPreset.DEFAULT.name)!!)
        }.getOrDefault(DnsPreset.DEFAULT)
        set(value) = prefs.edit().putString(KEY_DNS_PRESET, value.name).apply()

    var customDnsEnabled: Boolean
        get() = prefs.getBoolean(KEY_CUSTOM_DNS_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_CUSTOM_DNS_ENABLED, value).apply()

    var customDnsUrl: String
        get() = prefs.getString(KEY_CUSTOM_DNS_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_DNS_URL, value.trim()).apply()

    var pingMode: PingMode
        get() = runCatching {
            PingMode.valueOf(prefs.getString(KEY_PING_MODE, PingMode.URL_TEST.name)!!)
        }.getOrDefault(PingMode.URL_TEST)
        set(value) = prefs.edit().putString(KEY_PING_MODE, value.name).apply()

    var serverSortMode: ServerSortMode
        get() = runCatching {
            ServerSortMode.valueOf(prefs.getString(KEY_SERVER_SORT_MODE, ServerSortMode.SUBSCRIPTION_ORDER.name)!!)
        }.getOrDefault(ServerSortMode.SUBSCRIPTION_ORDER)
        set(value) = prefs.edit().putString(KEY_SERVER_SORT_MODE, value.name).apply()

    var serverSortOrder: com.velavpn.client.core.vpn.ServerSortOrder
        get() = runCatching {
            com.velavpn.client.core.vpn.ServerSortOrder.valueOf(
                prefs.getString(
                    KEY_SERVER_SORT_ORDER,
                    if (serverSortMode == ServerSortMode.BY_PING) {
                        com.velavpn.client.core.vpn.ServerSortOrder.PING_ASC.name
                    } else {
                        com.velavpn.client.core.vpn.ServerSortOrder.DEFAULT.name
                    },
                )!!
            )
        }.getOrDefault(com.velavpn.client.core.vpn.ServerSortOrder.DEFAULT)
        set(value) {
            val legacy = if (value == com.velavpn.client.core.vpn.ServerSortOrder.PING_ASC) {
                ServerSortMode.BY_PING
            } else {
                ServerSortMode.SUBSCRIPTION_ORDER
            }
            prefs.edit()
                .putString(KEY_SERVER_SORT_ORDER, value.name)
                .putString(KEY_SERVER_SORT_MODE, legacy.name)
                .apply()
        }

    var favoritesFirst: Boolean
        get() = prefs.getBoolean(KEY_FAVORITES_FIRST, false)
        set(value) = prefs.edit().putBoolean(KEY_FAVORITES_FIRST, value).apply()

    var hideUnreachableServers: Boolean
        get() = prefs.getBoolean(KEY_HIDE_UNREACHABLE, false)
        set(value) = prefs.edit().putBoolean(KEY_HIDE_UNREACHABLE, value).apply()

    var splitTunnelMode: SplitTunnelMode
        get() = runCatching {
            SplitTunnelMode.valueOf(
                prefs.getString(KEY_SPLIT_MODE, SplitTunnelMode.EXCLUDE_SELECTED.name)!!
            )
        }.getOrDefault(SplitTunnelMode.EXCLUDE_SELECTED)
        set(value) = prefs.edit().putString(KEY_SPLIT_MODE, value.name).apply()

    var splitTunnelPackages: Set<String>
        get() = prefs.getStringSet(KEY_SPLIT_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_SPLIT_PACKAGES, value).apply()

    var coreStrategy: CoreStrategy
        get() = runCatching {
            CoreStrategy.valueOf(prefs.getString(KEY_CORE_STRATEGY, CoreStrategy.AUTO.name)!!)
        }.getOrDefault(CoreStrategy.AUTO)
        set(value) = prefs.edit().putString(KEY_CORE_STRATEGY, value.name).apply()

    var tunnelMode: TunnelMode
        get() = runCatching {
            TunnelMode.valueOf(prefs.getString(KEY_TUNNEL_MODE, TunnelMode.TUN_AND_PROXY.name)!!)
        }.getOrDefault(TunnelMode.TUN_AND_PROXY)
        set(value) = prefs.edit().putString(KEY_TUNNEL_MODE, value.name).apply()

    var showSpeedInNotification: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_SPEED, false)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_SPEED, value).apply()

    var wakeLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAKELOCK_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_WAKELOCK_ENABLED, value).apply()

    var muxEnabled: Boolean
        get() = prefs.getBoolean(KEY_MUX_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_MUX_ENABLED, value).apply()

    var ipType: IpType
        get() = runCatching {
            IpType.valueOf(prefs.getString(KEY_IP_TYPE, IpType.IPV4.name)!!)
        }.getOrDefault(IpType.IPV4)
        set(value) = prefs.edit().putString(KEY_IP_TYPE, value.name).apply()

    var tlsFragmentEnabled: Boolean
        get() = prefs.getBoolean(KEY_TLS_FRAGMENT_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TLS_FRAGMENT_ENABLED, value).apply()

    var tlsFragmentPackets: String
        get() = prefs.getString(KEY_TLS_FRAGMENT_PACKETS, "tlshello") ?: "tlshello"
        set(value) = prefs.edit().putString(KEY_TLS_FRAGMENT_PACKETS, value.trim().ifBlank { "tlshello" }).apply()

    var tlsFragmentLength: String
        get() = prefs.getString(KEY_TLS_FRAGMENT_LENGTH, "10-20") ?: "10-20"
        set(value) = prefs.edit().putString(KEY_TLS_FRAGMENT_LENGTH, value.trim().ifBlank { "10-20" }).apply()

    var tlsFragmentInterval: String
        get() = prefs.getString(KEY_TLS_FRAGMENT_INTERVAL, "10-20") ?: "10-20"
        set(value) = prefs.edit().putString(KEY_TLS_FRAGMENT_INTERVAL, value.trim().ifBlank { "10-20" }).apply()

    var hy2DefaultUpMbps: Int
        get() = prefs.getInt(KEY_HY2_UP_MBPS, 50).coerceIn(1, 2000)
        set(value) = prefs.edit().putInt(KEY_HY2_UP_MBPS, value.coerceIn(1, 2000)).apply()

    var hy2DefaultDownMbps: Int
        get() = prefs.getInt(KEY_HY2_DOWN_MBPS, 150).coerceIn(1, 2000)
        set(value) = prefs.edit().putInt(KEY_HY2_DOWN_MBPS, value.coerceIn(1, 2000)).apply()

    var autoUpdateGeoEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE_GEO_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE_GEO_ENABLED, value).apply()

    var lastGeoAutoSyncAtMs: Long
        get() = prefs.getLong(KEY_LAST_GEO_AUTO_SYNC_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_GEO_AUTO_SYNC_AT, value).apply()

    var stallDetectionEnabled: Boolean
        get() = prefs.getBoolean(KEY_STALL_DETECTION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_STALL_DETECTION_ENABLED, value).apply()

    var monthlyTrafficMonth: String
        get() = trafficPrefs.getString(KEY_MONTHLY_TRAFFIC_MONTH, null)
            ?: prefs.getString(KEY_MONTHLY_TRAFFIC_MONTH, "")
            ?: ""
        set(value) = trafficPrefs.edit().putString(KEY_MONTHLY_TRAFFIC_MONTH, value).apply()

    var monthlyUplinkBytes: Long
        get() = (if (trafficPrefs.contains(KEY_MONTHLY_UPLINK_BYTES)) {
            trafficPrefs.getLong(KEY_MONTHLY_UPLINK_BYTES, 0L)
        } else {
            prefs.getLong(KEY_MONTHLY_UPLINK_BYTES, 0L)
        }).coerceAtLeast(0L)
        set(value) = trafficPrefs.edit().putLong(KEY_MONTHLY_UPLINK_BYTES, value.coerceAtLeast(0L)).apply()

    var monthlyDownlinkBytes: Long
        get() = (if (trafficPrefs.contains(KEY_MONTHLY_DOWNLINK_BYTES)) {
            trafficPrefs.getLong(KEY_MONTHLY_DOWNLINK_BYTES, 0L)
        } else {
            prefs.getLong(KEY_MONTHLY_DOWNLINK_BYTES, 0L)
        }).coerceAtLeast(0L)
        set(value) = trafficPrefs.edit().putLong(KEY_MONTHLY_DOWNLINK_BYTES, value.coerceAtLeast(0L)).apply()

    @Synchronized
    fun recordMonthlyTraffic(
        deltaUp: Long,
        deltaDown: Long,
        currentMonth: String = currentYearMonth(),
    ): Pair<Long, Long> {
        val safeUp = deltaUp.coerceAtLeast(0L)
        val safeDown = deltaDown.coerceAtLeast(0L)
        val storedMonth = monthlyTrafficMonth
        val baseUp = if (storedMonth == currentMonth) monthlyUplinkBytes else 0L
        val baseDown = if (storedMonth == currentMonth) monthlyDownlinkBytes else 0L
        val nextUp = baseUp + safeUp
        val nextDown = baseDown + safeDown
        trafficPrefs.edit()
            .putString(KEY_MONTHLY_TRAFFIC_MONTH, currentMonth)
            .putLong(KEY_MONTHLY_UPLINK_BYTES, nextUp)
            .putLong(KEY_MONTHLY_DOWNLINK_BYTES, nextDown)
            .apply()
        return nextUp to nextDown
    }

    @Synchronized
    fun getMonthlyTrafficForMonth(currentMonth: String = currentYearMonth()): Pair<Long, Long> {
        if (monthlyTrafficMonth != currentMonth) {
            return 0L to 0L
        }
        return monthlyUplinkBytes to monthlyDownlinkBytes
    }

    @Synchronized
    fun resetMonthlyTraffic(currentMonth: String = currentYearMonth()) {
        trafficPrefs.edit()
            .putString(KEY_MONTHLY_TRAFFIC_MONTH, currentMonth)
            .putLong(KEY_MONTHLY_UPLINK_BYTES, 0L)
            .putLong(KEY_MONTHLY_DOWNLINK_BYTES, 0L)
            .apply()
    }

    var geoAssetsUpdatedAtMs: Long
        get() = prefs.getLong(KEY_GEO_UPDATED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_GEO_UPDATED_AT, value).apply()

    var showTechDetails: Boolean
        get() = prefs.getBoolean(KEY_SHOW_TECH_DETAILS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_TECH_DETAILS, value).apply()

    /**
     * Alias for [showTechDetails] backing the Emerald OLED "Технические детали" toggle.
     * Defaults to `false` for clean list presentation; persisted in [KEY_SHOW_TECH_DETAILS].
     */
    var showTechnicalDetails: Boolean
        get() = showTechDetails
        set(value) {
            showTechDetails = value
        }

    var favoriteNodeIds: Set<Long>
        get() = prefs.getStringSet(KEY_FAVORITE_NODE_IDS, emptySet())
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet()
            ?: emptySet()
        set(value) = prefs.edit().putStringSet(
            KEY_FAVORITE_NODE_IDS,
            value.map { it.toString() }.toSet(),
        ).apply()

    var geoSource: GeoSource
        get() = runCatching {
            GeoSource.valueOf(prefs.getString(KEY_GEO_SOURCE, GeoSource.RUNETFREEDOM.name)!!)
        }.getOrDefault(GeoSource.RUNETFREEDOM)
        set(value) = prefs.edit().putString(KEY_GEO_SOURCE, value.name).apply()

    var customGeoIpUrl: String
        get() = prefs.getString(KEY_CUSTOM_GEOIP_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_GEOIP_URL, value.trim()).apply()

    var customGeoSiteUrl: String
        get() = prefs.getString(KEY_CUSTOM_GEOSITE_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_GEOSITE_URL, value.trim()).apply()

    var updateViaVpnEnabled: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_VIA_VPN, true)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_VIA_VPN, value).apply()

    var autoSelectModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SELECT_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SELECT_MODE, value).apply()

    var activeChainId: Long?
        get() = if (prefs.contains(KEY_ACTIVE_CHAIN_ID)) {
            prefs.getLong(KEY_ACTIVE_CHAIN_ID, -1L).takeIf { it > 0L }
        } else {
            null
        }
        set(value) {
            if (value == null) prefs.edit().remove(KEY_ACTIVE_CHAIN_ID).apply()
            else prefs.edit().putLong(KEY_ACTIVE_CHAIN_ID, value).apply()
        }

    var autoFailoverEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_FAILOVER, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_FAILOVER, value).apply()

    var xrayTunEngine: XrayTunEngine
        get() = XrayTunEngine.normalize(prefs.getString(KEY_XRAY_TUN_ENGINE, XrayTunEngine.VELA_TUN.name))
        set(value) = prefs.edit().putString(KEY_XRAY_TUN_ENGINE, XrayTunEngine.VELA_TUN.name).apply()

    var velaTunStackMode: VelaTunStackMode
        get() = runCatching {
            VelaTunStackMode.valueOf(prefs.getString(KEY_VELA_TUN_STACK_MODE, VelaTunStackMode.GVISOR.name)!!)
        }.getOrDefault(VelaTunStackMode.GVISOR)
        set(value) = prefs.edit().putString(KEY_VELA_TUN_STACK_MODE, value.name).apply()

    var blockQuicEnabled: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_QUIC_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_QUIC_ENABLED, value).apply()

    var localProxyShareEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_PROXY_SHARE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_PROXY_SHARE_ENABLED, value).apply()

    var killSwitchEnabled: Boolean
        get() = prefs.getBoolean(KEY_KILL_SWITCH_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_KILL_SWITCH_ENABLED, value).apply()

    var applyRoutingToRawJson: Boolean
        get() = prefs.getBoolean(KEY_APPLY_ROUTING_TO_RAW_JSON, false)
        set(value) = prefs.edit().putBoolean(KEY_APPLY_ROUTING_TO_RAW_JSON, value).apply()

    var autoCheckUpdatesEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()

    var updateCheckEtag: String?
        get() = prefs.getString(KEY_UPDATE_CHECK_ETAG, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) prefs.edit().remove(KEY_UPDATE_CHECK_ETAG).apply()
            else prefs.edit().putString(KEY_UPDATE_CHECK_ETAG, value).apply()
        }

    var lastUpdateCheckAtMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_AT, value).apply()

    fun saveSubscriptionDecryptionKey(subscriptionId: Long, key: String?) {
        if (subscriptionId <= 0L) return
        val clean = key?.trim().orEmpty()
        val k = "$KEY_SUB_DEC_KEY_PREFIX$subscriptionId"
        if (clean.isEmpty()) {
            prefs.edit().remove(k).apply()
        } else {
            prefs.edit().putString(k, clean).apply()
        }
    }

    fun getSubscriptionDecryptionKey(subscriptionId: Long): String? {
        if (subscriptionId <= 0L) return null
        return prefs.getString("$KEY_SUB_DEC_KEY_PREFIX$subscriptionId", null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun removeSubscriptionDecryptionKey(subscriptionId: Long) {
        if (subscriptionId <= 0L) return
        prefs.edit().remove("$KEY_SUB_DEC_KEY_PREFIX$subscriptionId").apply()
    }

    fun removeSubscriptionDecryptionKeys(subscriptionIds: Collection<Long>) {
        if (subscriptionIds.isEmpty()) return
        val editor = prefs.edit()
        subscriptionIds.forEach { id ->
            if (id > 0L) editor.remove("$KEY_SUB_DEC_KEY_PREFIX$id")
        }
        editor.apply()
    }

    companion object {
        private const val PREFS_FILE_NAME = "vela_vpn_secure_prefs"
        private const val TRAFFIC_PREFS_FILE_NAME = "vela_vpn_traffic_stats"
        const val KEY_HWID = "device_hwid_sha256"
        const val KEY_USER_AGENT = "sub_user_agent"
        const val DEFAULT_USER_AGENT = "Vela/1.0 (Android)"
        const val KEY_SEND_HEADERS = "send_device_headers"
        const val KEY_AUTO_UPDATE_START = "auto_update_on_start"
        const val KEY_AUTO_CONNECT = "auto_connect_on_start"
        const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
        const val KEY_SELECTED_NODE_ID = "selected_node_id"
        const val KEY_ROUTING_PRESET = "routing_preset"
        const val KEY_ROUTING_PROFILES_ENABLED = "routing_profiles_enabled"
        const val KEY_ROUTING_PROFILES_JSON = "routing_profiles_json"
        const val KEY_ACTIVE_ROUTING_PROFILE_ID = "active_routing_profile_id"
        const val KEY_BYPASS_COUNTRY = "bypass_country_code"
        const val KEY_FAKE_IP = "fake_ip_enabled"
        const val KEY_DNS_MODE = "dns_mode"
        const val KEY_DNS_PRESET = "dns_preset"
        const val KEY_AUTO_UPDATE_GEO_ENABLED = "auto_update_geo_enabled"
        const val KEY_LAST_GEO_AUTO_SYNC_AT = "last_geo_auto_sync_at_ms"
        const val KEY_STALL_DETECTION_ENABLED = "stall_detection_enabled"
        const val KEY_MONTHLY_TRAFFIC_MONTH = "monthly_traffic_month"
        const val KEY_MONTHLY_UPLINK_BYTES = "monthly_uplink_bytes"
        const val KEY_MONTHLY_DOWNLINK_BYTES = "monthly_downlink_bytes"
        const val KEY_CUSTOM_DNS_ENABLED = "custom_dns_enabled"
        const val KEY_CUSTOM_DNS_URL = "custom_dns_url"
        const val KEY_PING_MODE = "ping_mode"
        const val KEY_SERVER_SORT_MODE = "server_sort_mode"
        const val KEY_SERVER_SORT_ORDER = "server_sort_order"
        const val KEY_FAVORITES_FIRST = "servers_favorites_first"
        const val KEY_HIDE_UNREACHABLE = "hide_unreachable_servers"
        const val KEY_SPLIT_MODE = "split_tunnel_mode"
        const val KEY_SPLIT_PACKAGES = "split_tunnel_packages"
        const val KEY_CORE_STRATEGY = "core_strategy"
        const val KEY_TUNNEL_MODE = "tunnel_mode"
        const val KEY_NOTIFY_SPEED = "show_speed_in_notification"
        const val KEY_WAKELOCK_ENABLED = "wakelock_enabled"
        const val KEY_MUX_ENABLED = "mux_enabled"
        const val KEY_IP_TYPE = "ip_type"
        const val KEY_TLS_FRAGMENT_ENABLED = "tls_fragment_enabled"
        const val KEY_TLS_FRAGMENT_PACKETS = "tls_fragment_packets"
        const val KEY_TLS_FRAGMENT_LENGTH = "tls_fragment_length"
        const val KEY_TLS_FRAGMENT_INTERVAL = "tls_fragment_interval"
        const val KEY_HY2_UP_MBPS = "hy2_default_up_mbps"
        const val KEY_HY2_DOWN_MBPS = "hy2_default_down_mbps"
        const val KEY_GEO_UPDATED_AT = "geo_assets_updated_at"
        const val KEY_SHOW_TECH_DETAILS = "show_tech_details"
        const val KEY_FAVORITE_NODE_IDS = "favorite_node_ids"
        const val KEY_GEO_SOURCE = "geo_source"
        const val KEY_CUSTOM_GEOIP_URL = "custom_geoip_url"
        const val KEY_CUSTOM_GEOSITE_URL = "custom_geosite_url"
        const val KEY_UPDATE_VIA_VPN = "update_via_vpn_enabled"
        const val KEY_AUTO_SELECT_MODE = "auto_select_mode_enabled"
        const val KEY_ACTIVE_CHAIN_ID = "active_chain_id"
        const val KEY_AUTO_FAILOVER = "auto_failover_enabled"
        const val KEY_XRAY_TUN_ENGINE = "xray_tun_engine"
        const val KEY_VELA_TUN_STACK_MODE = "vela_tun_stack_mode"
        const val KEY_BLOCK_QUIC_ENABLED = "block_quic_enabled"
        const val KEY_LOCAL_PROXY_SHARE_ENABLED = "local_proxy_share_enabled"
        const val KEY_KILL_SWITCH_ENABLED = "kill_switch_enabled"
        const val KEY_APPLY_ROUTING_TO_RAW_JSON = "apply_routing_to_raw_json"
        const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates_enabled"
        const val KEY_UPDATE_CHECK_ETAG = "update_check_etag"
        const val KEY_LAST_UPDATE_CHECK_AT = "last_update_check_at_ms"
        const val KEY_SUB_DEC_KEY_PREFIX = "sub_dec_key_"

        fun currentYearMonth(nowMs: Long = System.currentTimeMillis()): String {
            val fmt = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US)
            return fmt.format(java.util.Date(nowMs))
        }
    }
}

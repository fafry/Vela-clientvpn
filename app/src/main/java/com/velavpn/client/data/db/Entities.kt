package com.velavpn.client.data.db

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Immutable
@Entity(
    tableName = "subscriptions",
    indices = [Index(value = ["url"])],
)
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireEpochSec: Long = 0L,
    val updateIntervalHours: Int = 12,
    val supportUrl: String? = null,
    val webPageUrl: String? = null,
    val announce: String? = null,
    val lastUpdatedMs: Long = System.currentTimeMillis(),
    val isEncrypted: Boolean = false,
    val isManualGroup: Boolean = false,
    /** Per-subscription HWID/device header override: null = inherit global setting. */
    val sendHwid: Boolean? = null,
)

@Immutable
@Entity(
    tableName = "server_nodes",
    foreignKeys = [
        ForeignKey(
            entity = SubscriptionEntity::class,
            parentColumns = ["id"],
            childColumns = ["subscriptionId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index(value = ["subscriptionId"])],
)
data class ServerNodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val subscriptionId: Long,
    val name: String,
    val flagEmoji: String,
    val countryCode: String,
    val protocol: String,
    val host: String,
    val port: Int,
    /** JSON-serialized ProxyOutboundSpec (or raw sing-box outbound/full JSON marker) */
    val outboundSpecJson: String,
    val rawUri: String,
    val latencyMs: Int? = null,
    val sortOrder: Int = 0,
    /** Optional raw full sing-box or Xray JSON returned directly by server instead of URI list */
    val rawFullSingBoxJson: String? = null,
    /** Detected raw format ("SING_BOX", "XRAY", or null) */
    val rawFormat: String? = null,
    /** Optional per-node preferred core override ("SING_BOX", "XRAY", or null) */
    val preferredCore: String? = null,
)

enum class RoutingMatchType {
    DOMAIN_SUFFIX,
    DOMAIN_KEYWORD,
    IP_CIDR,
}

enum class RoutingAction {
    PROXY,
    DIRECT,
    BLOCK,
}

@Immutable
@Entity(
    tableName = "routing_rules",
    indices = [Index(value = ["pattern", "matchType"])],
)
data class RoutingRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val matchType: String = RoutingMatchType.DOMAIN_SUFFIX.name,
    val action: String = RoutingAction.DIRECT.name,
    val enabled: Boolean = true,
)

@Immutable
@Entity(
    tableName = "proxy_chains",
    indices = [
        Index(value = ["entryNodeId"]),
        Index(value = ["exitNodeId"]),
    ],
)
data class ProxyChainEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val entryNodeId: Long,
    val exitNodeId: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

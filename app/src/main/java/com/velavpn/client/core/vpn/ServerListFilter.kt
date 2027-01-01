package com.velavpn.client.core.vpn

import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.ui.components.ServerBadgeFormatter

enum class ServerSortOrder(val label: String) {
    DEFAULT("По порядку"),
    PING_ASC("По пингу"),
    NAME_ASC("По имени"),
}

enum class ServerProtocolFilter(val label: String) {
    ALL("Все"),
    FAVORITES("Избранные"),
    VLESS("VLESS"),
    HY2("HY2"),
    TROJAN("Trojan"),
    VMESS("VMess"),
    SS("SS"),
    WG("WG"),
    AWG("AWG"),
    RAW("RAW"),
}

/**
 * Pure, testable search, protocol filter, favorites-first, and sorting logic
 * for the Servers screen.
 */
object ServerListFilter {

    fun matchesProtocol(
        node: ServerNodeEntity,
        filter: ServerProtocolFilter,
        favoriteIds: Set<Long>,
    ): Boolean = when (filter) {
        ServerProtocolFilter.ALL -> true
        ServerProtocolFilter.FAVORITES -> node.id in favoriteIds
        ServerProtocolFilter.VLESS -> node.protocol.equals("VLESS", ignoreCase = true)
        ServerProtocolFilter.HY2 -> node.protocol.equals("HYSTERIA2", ignoreCase = true)
        ServerProtocolFilter.TROJAN -> node.protocol.equals("TROJAN", ignoreCase = true)
        ServerProtocolFilter.VMESS -> node.protocol.equals("VMESS", ignoreCase = true)
        ServerProtocolFilter.SS -> node.protocol.equals("SHADOWSOCKS", ignoreCase = true)
        ServerProtocolFilter.WG ->
            node.protocol.equals("WIREGUARD", ignoreCase = true) ||
                node.protocol.equals("WG", ignoreCase = true)
        ServerProtocolFilter.AWG ->
            node.protocol.equals("AWG", ignoreCase = true) ||
                node.protocol.equals("AMNEZIAWG", ignoreCase = true)
        ServerProtocolFilter.RAW ->
            node.protocol.equals("RAW_XRAY", ignoreCase = true) ||
                node.protocol.equals("RAW_SINGBOX", ignoreCase = true) ||
                node.rawFormat.equals("XRAY", ignoreCase = true) ||
                node.rawFormat.equals("SING_BOX", ignoreCase = true)
    }

    fun matchesQuery(
        node: ServerNodeEntity,
        query: String,
        subscriptionTitle: String = "",
    ): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        val badge = ServerBadgeFormatter.resolve(node.name, node.countryCode, node.flagEmoji)
        return node.name.contains(q, ignoreCase = true) ||
            badge.cleanTitle.contains(q, ignoreCase = true) ||
            (badge.countryCode?.contains(q, ignoreCase = true) == true) ||
            badge.fallbackCode.contains(q, ignoreCase = true) ||
            (badge.flagEmoji?.contains(q) == true) ||
            node.host.contains(q, ignoreCase = true) ||
            node.countryCode.contains(q, ignoreCase = true) ||
            node.flagEmoji.contains(q) ||
            subscriptionTitle.contains(q, ignoreCase = true)
    }

    fun countByFilter(
        nodes: List<ServerNodeEntity>,
        favoriteIds: Set<Long>,
    ): Map<ServerProtocolFilter, Int> {
        val counts = LinkedHashMap<ServerProtocolFilter, Int>(ServerProtocolFilter.entries.size)
        for (filter in ServerProtocolFilter.entries) {
            counts[filter] = nodes.count { matchesProtocol(it, filter, favoriteIds) }
        }
        return counts
    }

    fun filterAndSort(
        nodes: List<ServerNodeEntity>,
        query: String = "",
        subscriptionTitleBySubId: Map<Long, String> = emptyMap(),
        protocolFilter: ServerProtocolFilter = ServerProtocolFilter.ALL,
        sortOrder: ServerSortOrder = ServerSortOrder.DEFAULT,
        favoritesFirst: Boolean = false,
        favoriteIds: Set<Long> = emptySet(),
        hideUnreachable: Boolean = false,
    ): List<ServerNodeEntity> {
        val filtered = nodes.filter { node ->
            if (hideUnreachable && node.latencyMs != null && node.latencyMs <= 0) {
                return@filter false
            }
            if (!matchesProtocol(node, protocolFilter, favoriteIds)) {
                return@filter false
            }
            val subTitle = subscriptionTitleBySubId[node.subscriptionId].orEmpty()
            matchesQuery(node, query, subTitle)
        }

        val comparator = Comparator<ServerNodeEntity> { a, b ->
            if (favoritesFirst) {
                val aFav = if (a.id in favoriteIds) 0 else 1
                val bFav = if (b.id in favoriteIds) 0 else 1
                if (aFav != bFav) return@Comparator aFav - bFav
            }
            when (sortOrder) {
                ServerSortOrder.DEFAULT -> compareValues(a.sortOrder, b.sortOrder)
                ServerSortOrder.NAME_ASC -> {
                    val nameCmp = a.name.trim().lowercase().compareTo(b.name.trim().lowercase())
                    if (nameCmp != 0) nameCmp else compareValues(a.sortOrder, b.sortOrder)
                }
                ServerSortOrder.PING_ASC -> {
                    val aRank = pingBucket(a.latencyMs)
                    val bRank = pingBucket(b.latencyMs)
                    if (aRank != bRank) return@Comparator aRank - bRank
                    if (aRank == 0) {
                        val msCmp = compareValues(a.latencyMs ?: Int.MAX_VALUE, b.latencyMs ?: Int.MAX_VALUE)
                        if (msCmp != 0) return@Comparator msCmp
                    }
                    compareValues(a.sortOrder, b.sortOrder)
                }
            }
        }

        return filtered.sortedWith(comparator)
    }

    private fun pingBucket(latencyMs: Int?): Int = when {
        latencyMs != null && latencyMs > 0 -> 0
        latencyMs == null -> 1
        else -> 2
    }
}

package com.happvpn.client.core.vpn

import java.io.File
import java.util.UUID

/**
 * File-backed IPC payload transport for oversized VPN configs and failover contexts,
 * avoiding Android Binder's 1 MB TransactionTooLargeException on Intent extras.
 */
object VpnIpcPayloadStore {
    private const val DIR_NAME = "ipc"
    private const val DEFAULT_MAX_AGE_MS = 5L * 60_000L

    fun writePayload(baseDir: File, prefix: String, content: String): File {
        val dir = File(baseDir, DIR_NAME).apply { mkdirs() }
        cleanupStalePayloads(dir)
        val file = File(dir, "${prefix}_${System.nanoTime()}_${UUID.randomUUID()}.json")
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    fun cleanupStalePayloads(
        dir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    ) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles { f ->
            f.isFile &&
                f.name.endsWith(".json") &&
                !f.name.startsWith("runtime_state") &&
                (nowMs - f.lastModified()) > maxAgeMs
        }?.forEach { stale ->
            runCatching { stale.delete() }
        }
    }

    fun readAndDelete(path: String?): String? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { file.delete() }
        }
    }

    fun encodeCooldowns(cooldowns: Map<Long, Long>): String =
        cooldowns.entries.joinToString(",") { "${it.key}:${it.value}" }

    fun decodeCooldowns(raw: String?): Map<Long, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<Long, Long>()
        for (entry in raw.split(',')) {
            val parts = entry.split(':')
            if (parts.size != 2) continue
            val id = parts[0].trim().toLongOrNull() ?: continue
            val until = parts[1].trim().toLongOrNull() ?: continue
            if (id > 0L && until > 0L) result[id] = until
        }
        return result
    }
}

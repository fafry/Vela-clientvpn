package com.velavpn.client.core.vpn

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

/**
 * File-backed IPC payload transport for oversized VPN configs and failover contexts,
 * avoiding Android Binder's 1 MB TransactionTooLargeException on Intent extras.
 *
 * Callers exchange only validated payload file names (`cfg_<uuid>.json`, `fo_<uuid>.json`,
 * `wcfg_<uuid>.json`) — never arbitrary filesystem paths.
 */
object VpnIpcPayloadStore {
    const val DIR_NAME = "ipc"
    const val MAX_PAYLOAD_BYTES = 4 * 1024 * 1024 // 4 MiB
    val ALLOWED_PREFIXES: Set<String> = setOf("cfg", "fo", "wcfg")
    private const val DEFAULT_MAX_AGE_MS = 5L * 60_000L
    private val SAFE_FILE_NAME_REGEX = Regex("^(cfg|fo|wcfg)_[A-Za-z0-9-]+\\.json$")

    fun isSafePayloadFileName(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) return false
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..") || fileName.contains('\u0000')) {
            return false
        }
        return SAFE_FILE_NAME_REGEX.matches(fileName)
    }

    fun writePayload(
        baseDir: File,
        prefix: String,
        content: String,
        maxBytes: Int = MAX_PAYLOAD_BYTES,
    ): File {
        require(prefix in ALLOWED_PREFIXES) { "Disallowed IPC payload prefix: $prefix" }
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxBytes) {
            "IPC payload exceeds maxBytes limit (${bytes.size} > $maxBytes)"
        }

        val dir = File(baseDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Failed to create IPC payload directory: ${dir.name}")
        }
        cleanupStalePayloads(dir)

        val fileName = "${prefix}_${UUID.randomUUID()}.json"
        val target = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")
        try {
            tmp.writeBytes(bytes)
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(target)) {
                throw IOException("Failed to atomically rename IPC payload temp file to $fileName")
            }
            return target
        } catch (e: IOException) {
            runCatching { tmp.delete() }
            throw e
        } catch (e: SecurityException) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    fun cleanupStalePayloads(
        dir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    ) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles { f ->
            if (!f.isFile) return@listFiles false
            val ageExceeded = (nowMs - f.lastModified()) > maxAgeMs
            if (!ageExceeded) return@listFiles false
            val name = f.name
            val isStalePayload = name.endsWith(".json") && !name.startsWith("runtime_state")
            val isOrphanTmp = name.endsWith(".tmp")
            isStalePayload || isOrphanTmp
        }?.forEach { stale ->
            runCatching { stale.delete() }
        }
    }

    fun readAndDelete(
        baseDir: File,
        fileName: String?,
        maxBytes: Int = MAX_PAYLOAD_BYTES,
    ): String? {
        if (!isSafePayloadFileName(fileName)) return null
        val safeName = fileName!!
        val dir = File(baseDir, DIR_NAME)
        if (!dir.exists() || !dir.isDirectory) return null

        val canonicalDir = try {
            dir.canonicalFile
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }

        val candidate = File(dir, safeName)
        if (isSymbolicLinkFailClosed(candidate)) return null

        val canonicalFile = try {
            candidate.canonicalFile
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }

        if (canonicalFile.parentFile != canonicalDir) return null
        if (isSymbolicLinkFailClosed(canonicalFile)) return null
        if (!canonicalFile.exists() || !canonicalFile.isFile) return null

        return try {
            if (canonicalFile.length() > maxBytes.toLong()) {
                return null
            }
            FileInputStream(canonicalFile).use { input ->
                val out = ByteArray(maxOf(canonicalFile.length().toInt(), 0))
                var offset = 0
                while (offset < out.size) {
                    val read = input.read(out, offset, out.size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (input.read() != -1) {
                    return null
                }
                String(out, 0, offset, Charsets.UTF_8)
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            // Delete ONLY the verified regular non-symlink file inside ipcDir.
            runCatching { canonicalFile.delete() }
        }
    }

    private fun isSymbolicLinkFailClosed(file: File): Boolean = try {
        Files.isSymbolicLink(file.toPath())
    } catch (_: IOException) {
        true
    } catch (_: SecurityException) {
        true
    } catch (_: java.nio.file.InvalidPathException) {
        true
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

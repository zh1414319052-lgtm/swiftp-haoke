// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import be.ppareit.swiftp.App
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Structured transfer history & received-files inbox (separate from raw protocol logs).
 */
data class TransferRecord(
    val id: String = "",
    val timestampMs: Long = 0L,
    val direction: String = DIR_UPLOAD, // UPLOAD (received by phone) or DOWNLOAD (sent by phone)
    val protocol: String = "FTP",
    val fileName: String = "",
    val filePath: String = "",
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val remoteIp: String = "",
    val username: String = "",
) {
    companion object {
        const val DIR_UPLOAD = "UPLOAD"
        const val DIR_DOWNLOAD = "DOWNLOAD"
    }
}

object TransferHistoryStore {

    private const val FILE_NAME = "transfer_history.json"
    private const val MAX_ENTRIES = 200
    private val gson = Gson()
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SwiFTP-HistoryWriter").apply { isDaemon = true }
    }

    @Volatile
    private var cache: MutableList<TransferRecord>? = null

    @JvmStatic
    fun record(
        direction: String,
        protocol: String,
        fileName: String,
        filePath: String,
        sizeBytes: Long,
        durationMs: Long,
        remoteIp: String?,
        username: String?,
    ) {
        val entry = TransferRecord(
            id = UUID.randomUUID().toString().substring(0, 8),
            timestampMs = System.currentTimeMillis(),
            direction = direction,
            protocol = protocol,
            fileName = fileName,
            filePath = filePath,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            remoteIp = (remoteIp ?: "-").removePrefix("/"),
            username = username ?: "anonymous",
        )
        val snapshot: List<TransferRecord>
        synchronized(lock) {
            val list = ensureLoadedLocked()
            list.add(0, entry)
            while (list.size > MAX_ENTRIES) {
                list.removeAt(list.size - 1)
            }
            snapshot = ArrayList(list)
        }
        writer.execute { saveToDisk(snapshot) }
    }

    @JvmStatic
    fun listAll(): List<TransferRecord> = synchronized(lock) {
        ArrayList(ensureLoadedLocked())
    }

    @JvmStatic
    fun clear() {
        synchronized(lock) {
            cache = mutableListOf()
        }
        writer.execute { saveToDisk(emptyList()) }
    }

    private fun ensureLoadedLocked(): MutableList<TransferRecord> {
        cache?.let { return it }
        val loaded = loadFromDisk().toMutableList()
        cache = loaded
        return loaded
    }

    private fun historyFile(): File = File(App.getAppContext().filesDir, FILE_NAME)

    private fun loadFromDisk(): List<TransferRecord> {
        val file = historyFile()
        if (!file.exists()) return emptyList()
        return try {
            val type = object : TypeToken<List<TransferRecord>>() {}.type
            gson.fromJson<List<TransferRecord>>(file.readText(Charsets.UTF_8), type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveToDisk(list: List<TransferRecord>) {
        synchronized(lock) {
            try {
                historyFile().writeText(gson.toJson(list), Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
    }
}

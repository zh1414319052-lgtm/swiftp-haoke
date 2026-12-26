// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import be.ppareit.swiftp.App
import be.ppareit.swiftp.server.SessionThread
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Live connection & bandwidth telemetry for the running FTP and optional Web Companion servers.
 * Purely local in-memory state; zero external telemetry or persistence overhead.
 */
data class ActiveClientInfo(
    val id: String,
    val protocol: String,
    val remoteIp: String,
    val username: String,
    val connectedAtMs: Long,
    val currentFile: String,
    val direction: String,
    val bytesTransferred: Long,
)

data class TrafficSnapshot(
    val activeClients: Int,
    val uploadBytesPerSec: Long,
    val downloadBytesPerSec: Long,
    val totalUploadBytes: Long,
    val totalDownloadBytes: Long,
    val lastFileName: String,
    val lastDirection: String,
)

object TransferMonitor {

    const val ACTION_STATS_UPDATED = "be.ppareit.swiftp.STATS_UPDATED"

    private class ClientRecord(
        val id: String,
        val protocol: String,
        val remoteIp: String,
        @Volatile var username: String,
        val connectedAtMs: Long,
        @Volatile var currentFile: String = "",
        @Volatile var direction: String = "",
        val bytesTransferred: AtomicLong = AtomicLong(0),
        val kickAction: Runnable?,
    )

    private val clients = ConcurrentHashMap<String, ClientRecord>()
    private val totalUp = AtomicLong(0)
    private val totalDown = AtomicLong(0)
    private val windowUp = AtomicLong(0)
    private val windowDown = AtomicLong(0)

    @Volatile private var uploadSpeedBps = 0L
    @Volatile private var downloadSpeedBps = 0L
    @Volatile private var lastFileName = ""
    @Volatile private var lastDirection = ""
    @Volatile private var lastSampleElapsed = SystemClock.elapsedRealtime()
    @Volatile private var lastBroadcastElapsed = 0L
    @Volatile private var lastActivityElapsed = SystemClock.elapsedRealtime()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tickLock = Any()
    private var running = false
    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            sampleSpeedAndBroadcast(forceBroadcast = false)
            mainHandler.postDelayed(this, 1000L)
        }
    }

    @JvmStatic
    fun onServerStarted() {
        resetCounters()
        synchronized(tickLock) {
            running = true
            mainHandler.removeCallbacks(ticker)
            mainHandler.postDelayed(ticker, 1000L)
        }
        broadcastNow()
    }

    @JvmStatic
    fun onServerStopped() {
        synchronized(tickLock) {
            running = false
            mainHandler.removeCallbacks(ticker)
        }
        clients.clear()
        uploadSpeedBps = 0L
        downloadSpeedBps = 0L
        broadcastNow()
    }

    @JvmStatic
    fun resetCounters() {
        totalUp.set(0)
        totalDown.set(0)
        windowUp.set(0)
        windowDown.set(0)
        uploadSpeedBps = 0L
        downloadSpeedBps = 0L
        lastFileName = ""
        lastDirection = ""
        lastSampleElapsed = SystemClock.elapsedRealtime()
        lastActivityElapsed = SystemClock.elapsedRealtime()
    }

    @JvmStatic
    fun registerFtpSession(session: SessionThread): String {
        val id = "ftp-${System.identityHashCode(session)}-${SystemClock.elapsedRealtimeNanos()}"
        val ip = cleanIp(session.remoteAddress)
        clients[id] = ClientRecord(
            id = id,
            protocol = "FTP",
            remoteIp = ip,
            username = session.userName ?: "-",
            connectedAtMs = System.currentTimeMillis(),
            kickAction = Runnable {
                session.closeDataSocket()
                session.quit()
            },
        )
        markActivity()
        broadcastThrottled()
        return id
    }

    @JvmStatic
    fun registerWebSession(remoteIp: String, username: String, kickAction: Runnable?): String {
        val id = "web-${SystemClock.elapsedRealtimeNanos()}"
        clients[id] = ClientRecord(
            id = id,
            protocol = "HTTP",
            remoteIp = cleanIp(remoteIp),
            username = username.ifEmpty { "anonymous" },
            connectedAtMs = System.currentTimeMillis(),
            kickAction = kickAction,
        )
        markActivity()
        broadcastThrottled()
        return id
    }

    @JvmStatic
    fun updateSessionUser(sessionId: String?, username: String?) {
        if (sessionId == null || username == null) return
        clients[sessionId]?.username = username
        markActivity()
        broadcastThrottled()
    }

    @JvmStatic
    fun setSessionTransfer(sessionId: String?, fileName: String?, direction: String?) {
        if (sessionId != null) {
            clients[sessionId]?.let { rec ->
                rec.currentFile = fileName ?: ""
                rec.direction = direction ?: ""
            }
        }
        if (!fileName.isNullOrEmpty()) {
            lastFileName = fileName
            lastDirection = direction ?: ""
        }
        markActivity()
        broadcastThrottled()
    }

    @JvmStatic
    fun unregisterSession(sessionId: String?) {
        if (sessionId == null) return
        clients.remove(sessionId)
        markActivity()
        broadcastNow()
    }

    @JvmStatic
    fun reportUploadBytes(sessionId: String?, bytes: Long) {
        if (bytes <= 0L) return
        totalUp.addAndGet(bytes)
        windowUp.addAndGet(bytes)
        if (sessionId != null) {
            clients[sessionId]?.bytesTransferred?.addAndGet(bytes)
        }
        markActivity()
    }

    @JvmStatic
    fun reportDownloadBytes(sessionId: String?, bytes: Long) {
        if (bytes <= 0L) return
        totalDown.addAndGet(bytes)
        windowDown.addAndGet(bytes)
        if (sessionId != null) {
            clients[sessionId]?.bytesTransferred?.addAndGet(bytes)
        }
        markActivity()
    }

    @JvmStatic
    fun kickClient(sessionId: String): Boolean {
        val rec = clients.remove(sessionId) ?: return false
        try {
            rec.kickAction?.run()
        } catch (_: Exception) {
        }
        broadcastNow()
        return true
    }

    @JvmStatic
    fun activeClientCount(): Int = clients.size

    @JvmStatic
    fun lastActivityElapsedMs(): Long = lastActivityElapsed

    @JvmStatic
    fun activeClients(): List<ActiveClientInfo> = clients.values
        .map {
            ActiveClientInfo(
                id = it.id,
                protocol = it.protocol,
                remoteIp = it.remoteIp,
                username = it.username,
                connectedAtMs = it.connectedAtMs,
                currentFile = it.currentFile,
                direction = it.direction,
                bytesTransferred = it.bytesTransferred.get(),
            )
        }
        .sortedByDescending { it.connectedAtMs }

    @JvmStatic
    fun snapshot(): TrafficSnapshot = TrafficSnapshot(
        activeClients = clients.size,
        uploadBytesPerSec = uploadSpeedBps,
        downloadBytesPerSec = downloadSpeedBps,
        totalUploadBytes = totalUp.get(),
        totalDownloadBytes = totalDown.get(),
        lastFileName = lastFileName,
        lastDirection = lastDirection,
    )

    @JvmStatic
    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(java.util.Locale.US, "%.2f GB", gb)
    }

    @JvmStatic
    fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"

    private fun markActivity() {
        lastActivityElapsed = SystemClock.elapsedRealtime()
    }

    private fun sampleSpeedAndBroadcast(forceBroadcast: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val elapsedMs = (now - lastSampleElapsed).coerceAtLeast(1L)
        lastSampleElapsed = now
        val up = windowUp.getAndSet(0L)
        val down = windowDown.getAndSet(0L)
        val prevUp = uploadSpeedBps
        val prevDown = downloadSpeedBps
        uploadSpeedBps = (up * 1000L) / elapsedMs
        downloadSpeedBps = (down * 1000L) / elapsedMs
        if (forceBroadcast || up > 0 || down > 0 || prevUp > 0 || prevDown > 0 || clients.isNotEmpty()) {
            broadcastNow()
        }
    }

    private fun broadcastThrottled() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBroadcastElapsed >= 400L) {
            broadcastNow()
        }
    }

    private fun broadcastNow() {
        lastBroadcastElapsed = SystemClock.elapsedRealtime()
        try {
            val ctx = App.getAppContext()
            ctx.sendBroadcast(Intent(ACTION_STATS_UPDATED).setPackage(ctx.packageName))
        } catch (_: Exception) {
        }
    }

    private fun cleanIp(raw: String?): String {
        if (raw.isNullOrEmpty()) return "-"
        return raw.removePrefix("/")
    }
}

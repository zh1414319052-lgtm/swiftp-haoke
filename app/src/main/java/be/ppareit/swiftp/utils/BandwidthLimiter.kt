// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.os.SystemClock
import be.ppareit.swiftp.FsSettings

/**
 * Lightweight token-bucket rate limiter protecting LAN bandwidth and device thermals.
 * Zero busy-waiting; skips cleanly when configured to 0 (unlimited).
 */
class BandwidthLimiter {

    private var windowStartMs = SystemClock.elapsedRealtime()
    private var bytesInWindow = 0L

    fun throttle(bytesTransferred: Long) {
        if (bytesTransferred <= 0L) return
        val limitKbps = FsSettings.getTransferSpeedLimitKbps()
        if (limitKbps <= 0) return

        val bytesPerSec = limitKbps * 1024L
        bytesInWindow += bytesTransferred
        val expectedMs = (bytesInWindow * 1000L) / bytesPerSec
        val elapsedMs = SystemClock.elapsedRealtime() - windowStartMs
        if (expectedMs > elapsedMs) {
            val sleepMs = (expectedMs - elapsedMs).coerceAtMost(1500L)
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        // Periodically rebase window so idle gaps don't accumulate huge burst credit
        val now = SystemClock.elapsedRealtime()
        if (now - windowStartMs >= 2000L) {
            windowStartMs = now
            bytesInWindow = 0L
        }
    }
}

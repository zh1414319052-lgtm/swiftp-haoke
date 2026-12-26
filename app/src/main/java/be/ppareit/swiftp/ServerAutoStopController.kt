// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import be.ppareit.swiftp.utils.LocalNetwork
import be.ppareit.swiftp.utils.TransferMonitor

/**
 * Guards server uptime with two user-configurable safety rules:
 * 1. Idle auto-stop: shuts down the server after N minutes with zero active connections/transfers.
 * 2. Network-change auto-stop: shuts down if the local Wi-Fi/LAN network drops or changes,
 *    using ConnectivityManager.NetworkCallback (no location permission required).
 */
class ServerAutoStopController(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var initialIp: String? = null
    private var started = false

    private val idleChecker = object : Runnable {
        override fun run() {
            if (!started) return
            val idleMinutes = FsSettings.getIdleAutoStopMinutes()
            if (idleMinutes > 0 && TransferMonitor.activeClientCount() == 0) {
                val idleMs = SystemClock.elapsedRealtime() - TransferMonitor.lastActivityElapsedMs()
                if (idleMs >= idleMinutes * 60_000L) {
                    Log.i(TAG, "Idle timeout (${idleMinutes}m) reached, stopping FTP server")
                    val localized = App.getLocalizedContext()
                    Toast.makeText(
                        localized,
                        localized.getString(R.string.auto_stop_idle_toast, idleMinutes),
                        Toast.LENGTH_LONG,
                    ).show()
                    FsService.stop()
                    return
                }
            }
            handler.postDelayed(this, IDLE_POLL_MS)
        }
    }

    @Synchronized
    fun start() {
        stop()
        started = true
        initialIp = LocalNetwork.getAddress()?.hostAddress

        if (FsSettings.getIdleAutoStopMinutes() > 0) {
            handler.postDelayed(idleChecker, IDLE_POLL_MS)
        }

        if (FsSettings.isAutoStopOnNetworkChangeEnabled()) {
            registerNetworkWatcher()
        }
    }

    @Synchronized
    fun stop() {
        started = false
        handler.removeCallbacksAndMessages(null)
        val cm = connectivityManager
        val cb = networkCallback
        if (cm != null && cb != null) {
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
        connectivityManager = null
    }

    private fun registerNetworkWatcher() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                handler.postDelayed({ verifyNetworkStillValid() }, 1500L)
            }

            override fun onAvailable(network: Network) {
                handler.postDelayed({ verifyNetworkStillValid() }, 1500L)
            }
        }
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
            connectivityManager = cm
            networkCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register network change watcher", e)
        }
    }

    private fun verifyNetworkStillValid() {
        if (!started || !FsSettings.isAutoStopOnNetworkChangeEnabled()) return
        val currentIp = LocalNetwork.getAddress()?.hostAddress
        val changed = currentIp == null || (initialIp != null && currentIp != initialIp)
        if (changed) {
            Log.i(TAG, "Local network changed ($initialIp -> $currentIp), stopping server")
            val localized = App.getLocalizedContext()
            Toast.makeText(
                localized,
                R.string.auto_stop_network_toast,
                Toast.LENGTH_LONG,
            ).show()
            FsService.stop()
        }
    }

    companion object {
        private const val TAG = "ServerAutoStop"
        private const val IDLE_POLL_MS = 15_000L
    }
}

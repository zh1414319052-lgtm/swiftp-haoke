// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import be.ppareit.swiftp.utils.LocalNetwork

/**
 * Optional boot auto-start receiver (disabled by default; opt-in under Advanced settings).
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!FsSettings.isStartOnBootEnabled()) return
        if (!LocalNetwork.isAvailable()) {
            Log.i(TAG, "Boot completed with start-on-boot enabled, but no local network is up yet")
            return
        }
        Log.i(TAG, "Starting FTP server after device boot")
        FsService.start()
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}

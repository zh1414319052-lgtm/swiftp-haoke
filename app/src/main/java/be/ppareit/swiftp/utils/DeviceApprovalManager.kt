// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import be.ppareit.swiftp.App
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.R
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * New-device connection alerts & optional interactive Allow/Deny gatekeeper.
 */
object DeviceApprovalManager {

    private const val TAG = "DeviceApproval"
    private const val ALERT_CHANNEL_ID = "be.ppareit.swiftp.notification.securityAlerts"
    const val ACTION_DECIDE = "be.ppareit.swiftp.DEVICE_APPROVAL_DECIDE"
    const val EXTRA_REQUEST_ID = "request_id"
    const val EXTRA_ALLOW = "allow"
    const val EXTRA_IP = "ip"

    private val nextNotifId = AtomicInteger(8200)
    private val notifiedIps: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val sessionApprovedIps: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private class PendingRequest(
        val id: Int,
        val normalizedIp: String,
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var approved: Boolean = false,
    )

    private val pending = ConcurrentHashMap<Int, PendingRequest>()

    @JvmStatic
    fun resetSessionState() {
        notifiedIps.clear()
        sessionApprovedIps.clear()
        for (req in pending.values) {
            req.approved = false
            req.latch.countDown()
        }
        pending.clear()
    }

    /**
     * Checks whether a connecting remote client IP should be admitted according to the user's
     * connection alert / approval setting. Safe to call from listener threads (never UI thread).
     */
    @JvmStatic
    fun checkIncomingClient(rawIp: String?, protocol: String): Boolean {
        val mode = FsSettings.getConnectionAlertMode()
        if (mode == "off") return true
        val cleanIp = (rawIp ?: "").removePrefix("/").trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1" || cleanIp == "::1") return true

        val prefIp = "/$cleanIp"
        if (sessionApprovedIps.contains(cleanIp)
            || FsSettings.getAllowList().contains(prefIp)
            || FsSettings.getAllowList().contains(cleanIp)
        ) {
            return true
        }

        if (mode == "notify") {
            if (notifiedIps.add(cleanIp)) {
                postNewDeviceNotification(cleanIp, protocol)
            }
            return true
        }

        // Gatekeeper approval mode: hold briefly (up to 30s) for user Allow/Deny tap
        val reqId = nextNotifId.incrementAndGet()
        val req = PendingRequest(reqId, cleanIp)
        pending[reqId] = req
        postApprovalNotification(reqId, cleanIp, protocol)
        try {
            req.latch.await(30L, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            pending.remove(reqId)
            cancelNotification(reqId)
        }
        return req.approved
    }

    @JvmStatic
    fun resolveDecision(requestId: Int, ip: String?, allow: Boolean) {
        val req = pending.remove(requestId)
        val cleanIp = (ip ?: req?.normalizedIp ?: "").removePrefix("/").trim()
        if (allow && cleanIp.isNotEmpty()) {
            sessionApprovedIps.add(cleanIp)
            addToAllowList(cleanIp)
        }
        if (req != null) {
            req.approved = allow
            req.latch.countDown()
        }
        cancelNotification(requestId)
    }

    private fun addToAllowList(cleanIp: String) {
        val keyIp = "/$cleanIp"
        val ipList = LinkedHashSet<String>(FsSettings.getIPList())
        ipList.add(keyIp)
        FsSettings.putIPList(ipList)
        val allowList = LinkedHashSet<String>(FsSettings.getAllowList())
        allowList.add(keyIp)
        FsSettings.preferences().edit().putStringSet("AllowIPs", allowList).apply()
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val localized = AppLanguageHelper.wrap(context)
        val channel = NotificationChannel(
            ALERT_CHANNEL_ID,
            localized.getString(R.string.security_alert_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        )
        channel.description = localized.getString(R.string.security_alert_channel_desc)
        nm.createNotificationChannel(channel)
    }

    private fun postNewDeviceNotification(ip: String, protocol: String) {
        val ctx = App.getAppContext()
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        ensureChannel(ctx)
        val localized = AppLanguageHelper.wrap(ctx)
        val notif = NotificationCompat.Builder(ctx, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.notification)
            .setContentTitle(localized.getString(R.string.security_new_device_title))
            .setContentText(localized.getString(R.string.security_new_device_text, ip, protocol))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(nextNotifId.incrementAndGet(), notif)
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission missing for device alert", e)
        }
    }

    private fun postApprovalNotification(reqId: Int, ip: String, protocol: String) {
        val ctx = App.getAppContext()
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        ensureChannel(ctx)
        val localized = AppLanguageHelper.wrap(ctx)

        val allowIntent = Intent(ctx, DeviceApprovalReceiver::class.java).apply {
            action = ACTION_DECIDE
            putExtra(EXTRA_REQUEST_ID, reqId)
            putExtra(EXTRA_IP, ip)
            putExtra(EXTRA_ALLOW, true)
        }
        val denyIntent = Intent(ctx, DeviceApprovalReceiver::class.java).apply {
            action = ACTION_DECIDE
            putExtra(EXTRA_REQUEST_ID, reqId)
            putExtra(EXTRA_IP, ip)
            putExtra(EXTRA_ALLOW, false)
        }
        val allowPi = PendingIntent.getBroadcast(
            ctx, reqId * 2, allowIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val denyPi = PendingIntent.getBroadcast(
            ctx, reqId * 2 + 1, denyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notif = NotificationCompat.Builder(ctx, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.notification)
            .setContentTitle(localized.getString(R.string.security_approval_title))
            .setContentText(localized.getString(R.string.security_approval_text, ip, protocol))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(30_000L)
            .addAction(0, localized.getString(R.string.security_approval_allow), allowPi)
            .addAction(0, localized.getString(R.string.security_approval_deny), denyPi)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(reqId, notif)
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission missing for device approval", e)
        }
    }

    private fun cancelNotification(reqId: Int) {
        try {
            NotificationManagerCompat.from(App.getAppContext()).cancel(reqId)
        } catch (_: Exception) {
        }
    }
}

class DeviceApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != DeviceApprovalManager.ACTION_DECIDE) return
        val reqId = intent.getIntExtra(DeviceApprovalManager.EXTRA_REQUEST_ID, -1)
        val allow = intent.getBooleanExtra(DeviceApprovalManager.EXTRA_ALLOW, false)
        val ip = intent.getStringExtra(DeviceApprovalManager.EXTRA_IP)
        if (reqId > 0) {
            DeviceApprovalManager.resolveDecision(reqId, ip, allow)
        }
    }
}

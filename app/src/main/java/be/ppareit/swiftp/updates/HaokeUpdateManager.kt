// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.updates

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import be.ppareit.swiftp.App
import be.ppareit.swiftp.BuildConfig
import be.ppareit.swiftp.R
import be.ppareit.swiftp.utils.AppLanguageHelper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/**
 * Haoke signed version-update checker for FTP Server (Free) (softwareId: 098e9b5c8f965dce).
 *
 * Strictly adheres to the Haoke v2 update contract:
 * - Quiet foreground check with 60s debounce and bounded 2-retry budget (1m, 5m)
 * - Manual check from About screen bypasses debounce/snooze/ignore (never bypassing crypto/identity)
 * - Ed25519 signature verification over exact decoded payload bytes against pinned public key
 * - Synchronous persistence at UI modal presentation boundary
 * - User-clicked external browser link only; zero telemetry, zero background polling, zero auto-install
 */
object HaokeUpdateManager {

    private const val TAG = "HaokeUpdateManager"
    const val SOFTWARE_ID = "098e9b5c8f965dce"
    const val DETAIL_PAGE_URL = "https://haoke.org/software/$SOFTWARE_ID"
    const val SOURCE_REPO_URL = "https://github.com/zh1414319052-lgtm/swiftp-haoke"

    const val PINNED_KEY_ID = "haoke-updates-000ef7a45a5a58d5"
    const val PINNED_PUBLIC_KEY_B64 = "+8cSV1C+t+6GipgPi3a2zjZ4T3W/Z+tZDKzzO4tQXOY="

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HaokeUpdateCheck").apply { isDaemon = true }
    }

    private val inFlight = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    @Volatile private var foreground = false
    @Volatile private var retryCountThisSession = 0
    private var retryRunnable: Runnable? = null
    private var hostActivityRef: WeakReference<Activity>? = null
    private var activeDialog: AlertDialog? = null

    @JvmStatic
    fun onHostResume(activity: Activity) {
        foreground = true
        hostActivityRef = WeakReference(activity)
        check(activity, manual = false)
    }

    @JvmStatic
    fun onHostPause(activity: Activity) {
        if (hostActivityRef?.get() === activity) {
            foreground = false
            generation.incrementAndGet()
            cancelPendingRetry()
            dismissDialog()
        }
    }

    @JvmStatic
    fun checkManual(activity: Activity) {
        foreground = true
        hostActivityRef = WeakReference(activity)
        cancelPendingRetry()
        Toast.makeText(activity, R.string.haoke_update_checking, Toast.LENGTH_SHORT).show()
        check(activity, manual = true)
    }

    private fun check(activity: Activity, manual: Boolean) {
        if (!inFlight.compareAndSet(false, true)) {
            return
        }
        val appCtx = activity.applicationContext
        val myGen = generation.get()
        val actRef = WeakReference(activity)

        ioExecutor.execute {
            try {
                val certSha = readInstalledCertSha256(appCtx)
                if (certSha == null) {
                    finishOnUi(actRef, myGen, manual) { a ->
                        if (manual) Toast.makeText(a, R.string.haoke_update_error, Toast.LENGTH_SHORT).show()
                    }
                    return@execute
                }
                val channel = if (BuildConfig.BUILD_TYPE == "qa") "qa" else "stable"
                val config = HaokeUpdateVerifier.Config(
                    softwareId = SOFTWARE_ID,
                    applicationId = appCtx.packageName,
                    channel = channel,
                    certificateSha256 = certSha,
                    publicKeys = mapOf(PINNED_KEY_ID to PINNED_PUBLIC_KEY_B64),
                )
                val device = HaokeUpdateVerifier.DeviceInfo(
                    versionCode = BuildConfig.VERSION_CODE,
                    sdkInt = Build.VERSION.SDK_INT,
                    supportedAbis = Build.SUPPORTED_ABIS.toList().ifEmpty { listOf("arm64-v8a") },
                )

                val prefs = scopedPrefs(appCtx, config)
                val now = System.currentTimeMillis()
                val lastCheckAt = prefs.getLong("lastCheckAt", 0L)
                if (!manual && lastCheckAt > 0L && now >= lastCheckAt && (now - lastCheckAt) < HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS) {
                    return@execute
                }
                prefs.edit().putLong("lastCheckAt", now).apply()

                val feedUrl = HaokeUpdateVerifier.feedUrl(config)
                val envelopeText = fetchHttpsStrict(feedUrl)
                val prevCheckpoint = loadCheckpoint(prefs)
                val receipt = HaokeUpdateVerifier.verifyEnvelope(
                    envelopeText = envelopeText,
                    config = config,
                    device = device,
                    checkpoint = prevCheckpoint,
                    nowMs = System.currentTimeMillis(),
                )
                saveCheckpoint(prefs, receipt.checkpoint)
                retryCountThisSession = 0

                if (receipt.availability != "available" || receipt.release == null) {
                    finishOnUi(actRef, myGen, manual) { a ->
                        if (manual) {
                            Toast.makeText(a, R.string.haoke_update_up_to_date, Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@execute
                }

                val release = receipt.release
                if (!manual && isSuppressed(prefs, release.versionCode, System.currentTimeMillis())) {
                    return@execute
                }

                finishOnUi(actRef, myGen, manual) { host ->
                    if (host.isFinishing || host.isDestroyed) return@finishOnUi
                    if (System.currentTimeMillis() >= receipt.expiresAtMs) return@finishOnUi
                    presentUpdateDialog(host, prefs, release, manual)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Update check ended (${e.message})")
                finishOnUi(actRef, myGen, manual) { a ->
                    if (manual) {
                        Toast.makeText(a, R.string.haoke_update_error, Toast.LENGTH_SHORT).show()
                    } else {
                        scheduleBoundedRetry()
                    }
                }
            } finally {
                inFlight.set(false)
            }
        }
    }

    private fun presentUpdateDialog(
        activity: Activity,
        prefs: android.content.SharedPreferences,
        release: HaokeUpdateVerifier.VerifiedRelease,
        manual: Boolean,
    ) {
        if (!manual && isSuppressed(prefs, release.versionCode, System.currentTimeMillis())) {
            return
        }
        // Persist synchronously at UI presentation boundary
        val ok = prefs.edit()
            .putInt("promptedVersionCode", release.versionCode)
            .remove("snoozedVersionCode")
            .putLong("snoozedUntil", 0L)
            .commit()
        if (!ok) return

        val notes = if (AppLanguageHelper.isChinesePrimary()) {
            release.notesZh.ifBlank { release.notesEn }
        } else {
            release.notesEn.ifBlank { release.notesZh }
        }
        val body = buildString {
            append(activity.getString(R.string.haoke_update_new_version_line, release.versionName))
            if (notes.isNotBlank()) {
                append("\n\n")
                append(notes)
            }
        }

        dismissDialog()
        activeDialog = AlertDialog.Builder(activity)
            .setTitle(R.string.haoke_update_dialog_title)
            .setMessage(body)
            .setPositiveButton(R.string.haoke_update_open_page) { _, _ ->
                openExternalReleaseUrl(activity, release.pageUrl)
            }
            .setNeutralButton(R.string.haoke_update_later) { _, _ ->
                prefs.edit()
                    .putInt("snoozedVersionCode", release.versionCode)
                    .putLong("snoozedUntil", System.currentTimeMillis() + HaokeUpdateVerifier.DAY_MS)
                    .apply()
            }
            .setNegativeButton(R.string.haoke_update_ignore) { _, _ ->
                prefs.edit()
                    .putInt("ignoredVersionCode", release.versionCode)
                    .apply()
            }
            .create()
        activeDialog?.show()
    }

    private fun openExternalReleaseUrl(activity: Activity, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.about_open_browser_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun scheduleBoundedRetry() {
        if (!foreground) return
        val delayMs = when (retryCountThisSession) {
            0 -> 60_000L
            1 -> 300_000L
            else -> return
        }
        retryCountThisSession++
        cancelPendingRetry()
        val task = Runnable {
            val act = hostActivityRef?.get() ?: return@Runnable
            if (foreground && !act.isFinishing && !act.isDestroyed) {
                check(act, manual = false)
            }
        }
        retryRunnable = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun cancelPendingRetry() {
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        retryRunnable = null
    }

    private fun dismissDialog() {
        try {
            activeDialog?.dismiss()
        } catch (_: Exception) {
        }
        activeDialog = null
    }

    private fun finishOnUi(ref: WeakReference<Activity>, myGen: Int, manual: Boolean, block: (Activity) -> Unit) {
        mainHandler.post {
            val act = ref.get() ?: return@post
            if (!manual && (!foreground || generation.get() != myGen)) return@post
            if (act.isFinishing || act.isDestroyed) return@post
            block(act)
        }
    }

    private fun fetchHttpsStrict(urlStr: String): String {
        val url = URL(urlStr)
        if (url.protocol != "https" || url.host != "haoke.org" || url.port != -1
            || !url.path.startsWith("/api/client-updates/v2/")
        ) {
            throw HaokeUpdateVerifier.UpdateException("UNTRUSTED_URL")
        }
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 12_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = conn.responseCode
            if (status != 200) throw HaokeUpdateVerifier.UpdateException("HTTP_REJECTED")
            val contentLen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                conn.contentLengthLong
            } else {
                conn.contentLength.toLong()
            }
            if (contentLen > HaokeUpdateVerifier.MAX_ENVELOPE_BYTES) {
                throw HaokeUpdateVerifier.UpdateException("ENVELOPE_TOO_LARGE")
            }
            conn.inputStream.use { ins ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > HaokeUpdateVerifier.MAX_ENVELOPE_BYTES) {
                        throw HaokeUpdateVerifier.UpdateException("ENVELOPE_TOO_LARGE")
                    }
                    out.write(buf, 0, n)
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun isSuppressed(prefs: android.content.SharedPreferences, versionCode: Int, nowMs: Long): Boolean {
        if (prefs.getInt("ignoredVersionCode", -1) == versionCode) return true
        val snoozedVer = prefs.getInt("snoozedVersionCode", -1)
        val snoozedUntil = prefs.getLong("snoozedUntil", 0L)
        if (snoozedVer == -1 || snoozedVer == versionCode) {
            if (snoozedUntil > nowMs) return true
            if (snoozedVer == versionCode && snoozedUntil > 0L) return false
        }
        return prefs.getInt("promptedVersionCode", -1) == versionCode
    }

    private fun scopedPrefs(context: Context, config: HaokeUpdateVerifier.Config): android.content.SharedPreferences {
        val raw = "${config.softwareId}|${config.applicationId}|${config.channel}|${config.certificateSha256}"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return context.getSharedPreferences("haoke_updates_v2_$hash", Context.MODE_PRIVATE)
    }

    private fun loadCheckpoint(prefs: android.content.SharedPreferences): HaokeUpdateVerifier.Checkpoint? {
        val rev = prefs.getInt("cp_revision", -1)
        val digest = prefs.getString("cp_digest", null)
        val maxVer = prefs.getInt("cp_max_ver", -1)
        if (rev < 0 || digest.isNullOrEmpty() || maxVer < 0) return null
        return HaokeUpdateVerifier.Checkpoint(rev, digest, maxVer)
    }

    private fun saveCheckpoint(prefs: android.content.SharedPreferences, cp: HaokeUpdateVerifier.Checkpoint) {
        prefs.edit()
            .putInt("cp_revision", cp.revision)
            .putString("cp_digest", cp.digest)
            .putInt("cp_max_ver", cp.maxVersionCode)
            .apply()
    }

    @Suppress("DEPRECATION")
    private fun readInstalledCertSha256(context: Context): String? {
        return try {
            val pm = context.packageManager
            val sigBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val si = pi.signingInfo
                val sigs = if (si?.hasMultipleSigners() == true) si.apkContentsSigners else si?.signingCertificateHistory
                sigs?.firstOrNull()?.toByteArray()
            } else {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                pi.signatures?.firstOrNull()?.toByteArray()
            }
            if (sigBytes == null) return null
            MessageDigest.getInstance("SHA-256").digest(sigBytes)
                .joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }
}

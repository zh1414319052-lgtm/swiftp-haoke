// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import be.ppareit.swiftp.R
import be.ppareit.swiftp.Util
import be.ppareit.swiftp.utils.AllowedFolders
import be.ppareit.swiftp.utils.AppLanguageHelper
import be.ppareit.swiftp.utils.LocalNetwork
import be.ppareit.swiftp.utils.StorageAccessMode
import be.ppareit.swiftp.utils.StorageAccessModeStore

/**
 * Background keep-alive & connection health check screen.
 * Read-only inspection of battery optimization, notification, storage access, and LAN/IPv6 state,
 * with one-tap shortcuts to system settings pages and concise OEM ROM tips.
 */
class HealthCheckActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    override fun attachBaseContext(newBase: Context) {
        AppLanguageHelper.applyToDefaultLocale()
        super.attachBaseContext(AppLanguageHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.simple_list_screen_layout)
        AppToolbar.install(this)
        setTitle(R.string.health_title)
        listContainer = findViewById(R.id.screen_list_container)
    }

    override fun onResume() {
        super.onResume()
        refreshChecks()
    }

    private fun refreshChecks() {
        listContainer.removeAllViews()

        // 1. Battery optimization exemption
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm != null) {
            pm.isIgnoringBatteryOptimizations(packageName)
        } else true
        addCheckCard(
            title = getString(R.string.health_battery_title),
            ok = ignoringBattery,
            detail = getString(
                if (ignoringBattery) R.string.health_battery_ok else R.string.health_battery_warn
            ),
            actionLabel = if (ignoringBattery) null else getString(R.string.health_open_settings),
            action = { openBatterySettings() },
        )

        // 2. Notification permission
        val notifVisible = FsNotification.isVisible(this)
        addCheckCard(
            title = getString(R.string.health_notif_title),
            ok = notifVisible,
            detail = getString(
                if (notifVisible) R.string.health_notif_ok else R.string.health_notif_warn
            ),
            actionLabel = if (notifVisible) null else getString(R.string.health_open_settings),
            action = { openNotificationSettings() },
        )

        // 3. Storage access
        val mode = StorageAccessModeStore.current()
        val storageOk = (mode == StorageAccessMode.ALL_FILES && Util.hasFullSdCardAccess())
                || (mode == StorageAccessMode.SELECTED_FOLDERS && AllowedFolders.hasSavedFolders())
        addCheckCard(
            title = getString(R.string.health_storage_title),
            ok = storageOk,
            detail = getString(
                if (storageOk) R.string.health_storage_ok else R.string.health_storage_warn
            ),
            actionLabel = if (storageOk) null else getString(R.string.allowed_folders_title),
            action = { startActivity(Intent(this, AllowedFoldersActivity::class.java)) },
        )

        // 4. Local network (IPv4 + IPv6)
        val ipv4 = LocalNetwork.getAllAddresses()
        val ipv6 = LocalNetwork.getAllIpv6Addresses()
        val netOk = ipv4.isNotEmpty()
        val netDetail = if (netOk) {
            buildString {
                append(getString(R.string.health_network_ok))
                append("\nIPv4: ")
                append(ipv4.joinToString(", ") { it.hostAddress ?: "" })
                if (ipv6.isNotEmpty()) {
                    append("\nIPv6: ")
                    append(ipv6.joinToString(", ") { (it.hostAddress ?: "").substringBefore('%') })
                }
            }
        } else {
            getString(
                if (LocalNetwork.onlyMobileDataIsUp()) R.string.running_summary_failed_mobile_only
                else R.string.running_summary_failed_no_network
            )
        }
        addCheckCard(
            title = getString(R.string.health_network_title),
            ok = netOk,
            detail = netDetail,
            actionLabel = getString(R.string.health_open_wifi),
            action = { openWifiSettings() },
        )

        // 5. OEM ROM keep-alive tips card
        addTipCard(
            title = getString(R.string.health_oem_title, Build.MANUFACTURER),
            body = getString(R.string.health_oem_tips),
        )
    }

    private fun addCheckCard(
        title: String,
        ok: Boolean,
        detail: String,
        actionLabel: String?,
        action: () -> Unit,
    ) {
        val dp = resources.displayMetrics.density
        val inkPrimary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_primary)
        val inkSecondary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_secondary)
        val pri = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_primary)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glacial_card_18)
            elevation = 1.5f * dp
            val p = (14 * dp).toInt()
            setPadding(p, p, p, (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        val badge = if (ok) "✅ " else "⚠️ "
        box.addView(TextView(this).apply {
            text = badge + title
            textSize = 15f
            setTextColor(inkPrimary)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = detail
            textSize = 12.8f
            setTextColor(inkSecondary)
            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
        })
        if (actionLabel != null) {
            box.addView(androidx.appcompat.widget.AppCompatButton(this).apply {
                text = actionLabel
                isAllCaps = false
                textSize = 12.5f
                stateListAnimator = null
                setBackgroundResource(R.drawable.bg_glacial_btn_secondary)
                setTextColor(pri)
                setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (36 * dp).toInt(),
                ).apply {
                    gravity = Gravity.END
                    topMargin = (4 * dp).toInt()
                }
                setOnClickListener { action() }
            })
        }
        listContainer.addView(box)
    }

    private fun addTipCard(title: String, body: String) {
        val dp = resources.displayMetrics.density
        val inkPrimary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_primary)
        val inkSecondary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_secondary)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glacial_card_18)
            elevation = 1.5f * dp
            val p = (14 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 14.5f
            setTextColor(inkPrimary)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = body
            textSize = 12.8f
            setTextColor(inkSecondary)
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })
        listContainer.addView(box)
    }

    private fun openBatterySettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        Toast.makeText(this, R.string.about_open_browser_failed, Toast.LENGTH_SHORT).show()
    }

    private fun openNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun openWifiSettings() {
        try {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import androidx.appcompat.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.text.util.Linkify
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceFragmentCompat
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import be.ppareit.swiftp.App
import be.ppareit.swiftp.FsService
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.R
import be.ppareit.swiftp.Util
import be.ppareit.swiftp.server.ServerProblem
import be.ppareit.swiftp.server.UserPermission
import be.ppareit.swiftp.users.TempGuestStore
import be.ppareit.swiftp.users.UserStore
import be.ppareit.swiftp.utils.AllowedFolders
import be.ppareit.swiftp.utils.FTPSSockets
import be.ppareit.swiftp.utils.LocalNetwork
import be.ppareit.swiftp.utils.StorageAccessMode
import be.ppareit.swiftp.utils.StorageAccessModeStore
import be.ppareit.swiftp.utils.TransferHistoryStore
import be.ppareit.swiftp.utils.TransferMonitor
import be.ppareit.swiftp.utils.Tv

/**
 * Style A (Glacial Frosted Light / Dark) native Home Dashboard screen.
 * 1:1 faithful visual hierarchy with zero nested scroll conflicts and reduced-motion aware transitions.
 */
class HomeDashboardFragment : Fragment() {

    private val handler = Handler(Looper.getMainLooper())
    private var failureSummary = 0
    private var pulseAnimator: ObjectAnimator? = null
    private var lastLivePanelVisible: Boolean? = null

    private val fullAccess = FullAccessRequest(this) { updateAllowedFoldersRow() }

    private lateinit var heroCard: ViewGroup
    private lateinit var headerSubtitle: TextView
    private lateinit var profileChipText: TextView
    private lateinit var problemBanner: View
    private lateinit var problemText: TextView
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var powerSwitch: SwitchCompat
    private lateinit var livePanel: LinearLayout
    private lateinit var ftpPill: View
    private lateinit var ftpUrlView: TextView
    private lateinit var ftpExtraView: TextView
    private lateinit var webPill: View
    private lateinit var webUrlView: TextView
    private lateinit var metricUpVal: TextView
    private lateinit var metricDownVal: TextView
    private lateinit var metricTotalVal: TextView
    private lateinit var recentFileView: TextView

    private lateinit var guestBadge: TextView
    private lateinit var historyBadge: TextView
    private lateinit var healthStatusView: TextView

    private lateinit var webSwitch: SwitchCompat
    private lateinit var webSummaryView: TextView
    private lateinit var notifRow: View
    private lateinit var notifDivider: View
    private lateinit var notifSwitch: SwitchCompat
    private lateinit var usersSummaryView: TextView
    private lateinit var usersFixBadge: TextView
    private lateinit var foldersSummaryView: TextView
    private lateinit var foldersFixBadge: TextView
    private lateinit var advancedSummaryView: TextView

    private var foldersShowingFix = false

    private val fsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action == TransferMonitor.ACTION_STATS_UPDATED) {
                updateRunningState(animate = false)
                return
            }
            if (action == FsService.ACTION_PROBLEM_CHANGED) {
                updateProblemBanner()
                return
            }
            handler.removeCallbacksAndMessages(null)
            if (action == FsService.ACTION_FAILEDTOSTART) {
                failureSummary = summaryFor(intent)
            }
            updateRunningState(animate = true)
            updateProblemBanner()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = inflater.inflate(R.layout.fragment_home_dashboard, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindViews(view)
        bindActions(view)
    }

    private fun bindViews(v: View) {
        val titleView = v.findViewById<TextView>(R.id.home_app_title)
        titleView.setText(if (App.isFreeVersion()) R.string.swiftp_name_free else R.string.swiftp_name)

        heroCard = v.findViewById(R.id.home_hero_card)
        headerSubtitle = v.findViewById(R.id.home_header_subtitle)
        profileChipText = v.findViewById(R.id.home_profile_chip_text)
        problemBanner = v.findViewById(R.id.home_problem_banner)
        problemText = v.findViewById(R.id.home_problem_text)
        statusDot = v.findViewById(R.id.home_status_dot)
        statusTitle = v.findViewById(R.id.home_status_title)
        statusSubtitle = v.findViewById(R.id.home_status_subtitle)
        powerSwitch = v.findViewById(R.id.home_power_switch)
        livePanel = v.findViewById(R.id.home_live_panel)
        ftpPill = v.findViewById(R.id.home_ftp_pill)
        ftpUrlView = v.findViewById(R.id.home_ftp_url)
        ftpExtraView = v.findViewById(R.id.home_ftp_extra)
        webPill = v.findViewById(R.id.home_web_pill)
        webUrlView = v.findViewById(R.id.home_web_url)
        metricUpVal = v.findViewById(R.id.home_metric_up_val)
        metricDownVal = v.findViewById(R.id.home_metric_down_val)
        metricTotalVal = v.findViewById(R.id.home_metric_total_val)
        recentFileView = v.findViewById(R.id.home_recent_file)

        guestBadge = v.findViewById(R.id.tile_guest_badge)
        historyBadge = v.findViewById(R.id.tile_history_badge)
        healthStatusView = v.findViewById(R.id.tile_health_status)

        webSwitch = v.findViewById(R.id.switch_web_companion)
        webSummaryView = v.findViewById(R.id.row_web_summary)
        notifRow = v.findViewById(R.id.row_notification)
        notifDivider = v.findViewById(R.id.divider_notif)
        notifSwitch = v.findViewById(R.id.switch_notification)
        usersSummaryView = v.findViewById(R.id.row_users_summary)
        usersFixBadge = v.findViewById(R.id.row_users_fix)
        foldersSummaryView = v.findViewById(R.id.row_folders_summary)
        foldersFixBadge = v.findViewById(R.id.row_folders_fix)
        advancedSummaryView = v.findViewById(R.id.row_advanced_summary)
    }

    private fun bindActions(v: View) {
        v.findViewById<View>(R.id.home_profile_chip).setOnClickListener {
            FeatureDialogs.showSceneProfilesDialog(requireContext()) { refreshAll() }
        }
        problemBanner.setOnClickListener {
            FsService.clearProblem()
            updateProblemBanner()
        }
        ftpPill.setOnClickListener { copyFtpAddress() }
        webPill.setOnClickListener { copyWebAddress() }

        val openClients = View.OnClickListener {
            FeatureDialogs.showActiveClientsDialog(requireContext())
        }
        v.findViewById<View>(R.id.home_metrics_grid).setOnClickListener(openClients)
        v.findViewById<View>(R.id.home_clients_bar).setOnClickListener(openClients)

        v.findViewById<View>(R.id.tile_qr).setOnClickListener {
            QrConnectDialog.show(requireContext())
        }
        v.findViewById<View>(R.id.tile_guest).setOnClickListener {
            FeatureDialogs.showTempGuestDialog(requireContext())
        }
        v.findViewById<View>(R.id.tile_history).setOnClickListener {
            startActivity(Intent(requireContext(), TransferHistoryActivity::class.java))
        }
        v.findViewById<View>(R.id.tile_trash).setOnClickListener {
            startActivity(Intent(requireContext(), TrashActivity::class.java))
        }
        v.findViewById<View>(R.id.tile_clipboard).setOnClickListener {
            FeatureDialogs.showLanClipboardDialog(requireContext())
        }
        v.findViewById<View>(R.id.tile_profiles).setOnClickListener {
            FeatureDialogs.showSceneProfilesDialog(requireContext()) { refreshAll() }
        }
        v.findViewById<View>(R.id.tile_health).setOnClickListener {
            startActivity(Intent(requireContext(), HealthCheckActivity::class.java))
        }

        v.findViewById<View>(R.id.row_web_companion).setOnClickListener {
            webSwitch.toggle()
        }
        webSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != FsSettings.isWebCompanionEnabled()) {
                FsSettings.setWebCompanionEnabled(isChecked)
                updateWebRowSummary()
                FsService.restart()
            }
        }

        val isTv = Tv.isTv(requireContext())
        notifRow.visibility = if (isTv) View.GONE else View.VISIBLE
        notifDivider.visibility = if (isTv) View.GONE else View.VISIBLE
        notifRow.setOnClickListener { onServerNotificationToggled() }
        notifSwitch.setOnClickListener {
            // Keep actual checked state controlled by system permission result
            notifSwitch.isChecked = NotificationManagerCompat.from(requireContext()).areNotificationsEnabled()
            onServerNotificationToggled()
        }

        v.findViewById<View>(R.id.row_manage_users).setOnClickListener {
            startActivity(Intent(requireContext(), ManageUsersActivity::class.java))
        }
        v.findViewById<View>(R.id.row_allowed_folders).setOnClickListener {
            if (foldersShowingFix && FullAccessRequest.isOnlyChoice(requireContext())) {
                fullAccess.launch()
            } else {
                startActivity(Intent(requireContext(), AllowedFoldersActivity::class.java))
            }
        }
        v.findViewById<View>(R.id.row_advanced).setOnClickListener {
            openAdvancedSettings()
        }

        v.findViewById<View>(R.id.footer_help).setOnClickListener { showHelpDialog() }
        v.findViewById<View>(R.id.footer_about).setOnClickListener {
            startActivity(Intent(requireContext(), AboutActivity::class.java))
        }
    }

    private fun openAdvancedSettings() {
        val advanced = PreferenceFragment()
        val args = Bundle()
        args.putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, "preference_screen_advanced")
        advanced.arguments = args
        requireActivity().supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                android.R.anim.fade_in,
                android.R.anim.fade_out,
                android.R.anim.fade_in,
                android.R.anim.fade_out,
            )
            .replace(R.id.main_activity_fragment, advanced, "preference_screen_advanced")
            .addToBackStack("advanced")
            .commit()
    }

    private fun showHelpDialog() {
        val dlg = AlertDialog.Builder(requireContext())
            .setTitle(R.string.help_dlg_title)
            .setMessage(R.string.help_dlg_message)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dlg.show()
        dlg.findViewById<TextView>(android.R.id.message)?.let {
            Linkify.addLinks(it, Linkify.ALL)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        val filter = IntentFilter().apply {
            addAction(FsService.ACTION_STARTED)
            addAction(FsService.ACTION_STOPPED)
            addAction(FsService.ACTION_FAILEDTOSTART)
            addAction(FsService.ACTION_PROBLEM_CHANGED)
            addAction(TransferMonitor.ACTION_STATS_UPDATED)
        }
        ContextCompat.registerReceiver(
            requireActivity(), fsReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
        stopPulse()
        try {
            requireActivity().unregisterReceiver(fsReceiver)
        } catch (_: Exception) {
        }
    }

    private fun refreshAll() {
        if (!isAdded) return
        val profile = FsSettings.getActiveProfileName()
        profileChipText.text = if (profile.isNotEmpty()) profile else getString(R.string.dashboard_btn_profiles)
        updateHeaderSubtitle()
        updateRunningState(animate = false)
        updateProblemBanner()
        updateQuickTileBadges()
        updateWebRowSummary()
        updateNotificationRow()
        updateUsersRow()
        updateAllowedFoldersRow()
        updateAdvancedRowSummary()
    }

    private fun updateHeaderSubtitle() {
        val hasNet = LocalNetwork.getAllAddresses().isNotEmpty() || LocalNetwork.getAllIpv6Addresses().isNotEmpty()
        val netText = getString(if (hasNet) R.string.home_net_ready else R.string.home_net_offline)
        val ftpsText = getString(if (FTPSSockets.checkKeyStore()) R.string.home_ftps_ready else R.string.home_ftps_plain)
        headerSubtitle.text = "$netText · $ftpsText"
    }

    private fun updateRunningState(animate: Boolean) {
        if (!isAdded) return
        val running = FsService.isRunning()
        powerSwitch.setOnCheckedChangeListener(null)
        powerSwitch.isChecked = running
        powerSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) FsService.start() else FsService.stop()
        }

        if (running) {
            failureSummary = 0
            statusDot.setBackgroundResource(R.drawable.bg_glacial_dot_live)
            startPulse()
            statusTitle.setText(R.string.dashboard_status_running)

            val ipv4s = LocalNetwork.getAllAddresses()
            val ipv6s = LocalNetwork.getAllIpv6Addresses()
            val snap = TransferMonitor.snapshot()

            if (ipv4s.isEmpty() && ipv6s.isEmpty()) {
                statusSubtitle.setText(R.string.running_summary_failed_to_get_ip_address)
                setLivePanelVisible(false, animate)
                return
            }

            statusSubtitle.text = getString(R.string.home_running_clients_hint, snap.activeClients)
            setLivePanelVisible(true, animate)

            val port = FsSettings.getPortNumber()
            var ftpUrl = FsNotification.getPrimaryFtpUrl()
            if (ftpUrl == null && ipv6s.isNotEmpty()) {
                ftpUrl = FsNotification.formatFtpUrl(ipv6s[0], port)
            }
            ftpUrlView.text = ftpUrl ?: "-"
            val extraCount = if (ipv4s.isEmpty()) {
                (ipv6s.size - 1).coerceAtLeast(0)
            } else {
                (ipv4s.size - 1).coerceAtLeast(0) + ipv6s.size
            }
            if (extraCount > 0) {
                ftpExtraView.visibility = View.VISIBLE
                ftpExtraView.text = "+$extraCount"
            } else {
                ftpExtraView.visibility = View.GONE
            }

            val webUrl = if (FsService.isWebCompanionRunning()) FsNotification.getWebCompanionUrl() else null
            if (webUrl != null) {
                webPill.visibility = View.VISIBLE
                webUrlView.text = webUrl
            } else {
                webPill.visibility = View.GONE
            }

            metricUpVal.text = "↑ ${TransferMonitor.formatSpeed(snap.uploadBytesPerSec)}"
            metricDownVal.text = "↓ ${TransferMonitor.formatSpeed(snap.downloadBytesPerSec)}"
            metricTotalVal.text = TransferMonitor.formatBytes(snap.totalUploadBytes + snap.totalDownloadBytes)
            recentFileView.text = if (snap.lastFileName.isNotEmpty()) {
                getString(R.string.dashboard_last_transfer, snap.lastDirection, snap.lastFileName)
            } else {
                getString(R.string.home_no_recent_transfer)
            }
        } else {
            statusDot.setBackgroundResource(R.drawable.bg_glacial_dot_idle)
            stopPulse()
            statusTitle.setText(R.string.dashboard_status_stopped)
            setLivePanelVisible(false, animate)
            if (failureSummary != 0) {
                statusSubtitle.setText(failureSummary)
                handler.postDelayed({
                    if (!isAdded) return@postDelayed
                    failureSummary = 0
                    updateRunningState(animate = false)
                }, FAILURE_SHOWN_MS)
            } else {
                statusSubtitle.setText(R.string.running_summary_stopped)
            }
        }
    }

    private fun setLivePanelVisible(visible: Boolean, animate: Boolean) {
        if (lastLivePanelVisible == visible) return
        lastLivePanelVisible = visible
        if (animate && isMotionEnabled()) {
            val tr = AutoTransition().apply {
                duration = 240L
                interpolator = DecelerateInterpolator()
            }
            TransitionManager.beginDelayedTransition(heroCard, tr)
        }
        livePanel.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun startPulse() {
        if (!isMotionEnabled()) {
            statusDot.alpha = 1f
            return
        }
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.45f, 1f).apply {
            duration = 2000L
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        statusDot.alpha = 1f
    }

    private fun isMotionEnabled(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled() else true

    private fun updateProblemBanner() {
        val problem = FsService.getProblem()
        if (problem == null) {
            problemBanner.visibility = View.GONE
        } else {
            problemBanner.visibility = View.VISIBLE
            problemText.text = getString(
                PreferenceFragment.messageOf(problem),
                *FsService.getProblemArgs(),
            )
        }
    }

    private fun updateQuickTileBadges() {
        val guests = TempGuestStore.activeGuests().size
        guestBadge.visibility = if (guests > 0) View.VISIBLE else View.GONE
        if (guests > 0) guestBadge.text = guests.toString()

        val histCount = TransferHistoryStore.listAll().size
        historyBadge.visibility = if (histCount > 0) View.VISIBLE else View.GONE
        if (histCount > 0) historyBadge.text = if (histCount > 99) "99+" else histCount.toString()

        val score = computeHealthScore()
        healthStatusView.text = getString(
            if (score == 4) R.string.home_health_all_ok else R.string.home_health_partial,
            score,
        )
        healthStatusView.setTextColor(
            ContextCompat.getColor(
                requireContext(),
                if (score == 4) R.color.glacial_emerald_dark else R.color.glacial_amber,
            )
        )
    }

    private fun computeHealthScore(): Int {
        val ctx = requireContext()
        var ok = 0
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || pm == null || pm.isIgnoringBatteryOptimizations(ctx.packageName)) ok++
        if (FsNotification.isVisible(ctx)) ok++
        val mode = StorageAccessModeStore.current()
        if ((mode == StorageAccessMode.ALL_FILES && Util.hasFullSdCardAccess())
            || (mode == StorageAccessMode.SELECTED_FOLDERS && AllowedFolders.hasSavedFolders())
        ) ok++
        if (LocalNetwork.getAllAddresses().isNotEmpty()) ok++
        return ok
    }

    private fun updateWebRowSummary() {
        webSwitch.isChecked = FsSettings.isWebCompanionEnabled()
        webSummaryView.text = getString(R.string.home_web_row_summary, FsSettings.getWebCompanionPort())
    }

    private fun updateNotificationRow() {
        val ctx = requireContext()
        val enabled = NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        if (enabled && !notifSwitch.isChecked && FsService.isRunning()) {
            NotificationManagerCompat.from(ctx).notify(
                FsNotification.NOTIFICATION_ID, FsNotification.setupNotification(ctx)
            )
        }
        notifSwitch.isChecked = enabled
    }

    private fun updateUsersRow() {
        val users = UserStore.users()
        val anonymousAllowed = FsSettings.allowAnonymous()
        val activeGuests = TempGuestStore.activeGuests().size
        val enabledCount = users.count { it.enabled }
        var summary = when (users.size) {
            0 -> getString(R.string.manage_users_no_users)
            1 -> {
                val u = users[0]
                val perm = permissionLabel(u.accessPermission())
                if (u.enabled) "${u.username} ($perm)"
                else "${u.username} (${getString(R.string.user_disabled_tag)})"
            }
            else -> getString(R.string.manage_users_count_summary, enabledCount, users.size)
        }
        if (activeGuests > 0) {
            summary += " · " + getString(R.string.manage_users_guest_badge, activeGuests)
        }
        if (anonymousAllowed) {
            summary = getString(R.string.manage_users_with_anonymous, summary)
        }
        var showFix = !UserStore.hasAnyActiveLogin()
        val stranded = UserStore.strandedUsers()
        if (stranded.isNotEmpty()) {
            summary = getString(R.string.manage_users_folder_not_shared, stranded[0].username)
            showFix = true
        }
        usersSummaryView.text = summary
        usersFixBadge.visibility = if (showFix) View.VISIBLE else View.GONE
    }

    private fun updateAllowedFoldersRow() {
        val mode = StorageAccessModeStore.current()
        val names = AllowedFolders.names()
        var fix = false
        val summary = when {
            mode == StorageAccessMode.SELECTED_FOLDERS && names.isNotEmpty() -> TextUtils.join(", ", names)
            mode == StorageAccessMode.ALL_FILES && Util.hasFullSdCardAccess() -> getString(R.string.allowed_folders_full_access)
            FullAccessRequest.isOnlyChoice(requireContext()) -> {
                fix = true; getString(R.string.allowed_folders_allow_access)
            }
            mode == StorageAccessMode.SELECTED_FOLDERS -> {
                fix = true; getString(R.string.allowed_folders_choose)
            }
            else -> {
                fix = true; getString(R.string.allowed_folders_choose_access)
            }
        }
        foldersShowingFix = fix
        foldersSummaryView.text = summary
        foldersFixBadge.visibility = if (fix) View.VISIBLE else View.GONE
    }

    private fun updateAdvancedRowSummary() {
        val port = FsSettings.getPortNumber()
        val enc = FsSettings.getDefaultEncoding()
        val limit = FsSettings.getTransferSpeedLimitKbps()
        val speedTxt = if (limit <= 0) getString(R.string.speed_limit_unlimited) else "${limit / 1024} MB/s"
        val ftps = if (FTPSSockets.checkKeyStore()) "FTPS" else "FTP"
        advancedSummaryView.text = getString(R.string.home_advanced_summary, port, enc, speedTxt, ftps)
    }

    private fun permissionLabel(p: UserPermission): String = when (p) {
        UserPermission.READ_ONLY -> getString(R.string.user_perm_read_only)
        UserPermission.UPLOAD_ONLY -> getString(R.string.user_perm_upload_only)
        UserPermission.READ_WRITE -> getString(R.string.user_perm_read_write)
    }

    private fun copyFtpAddress() {
        val url = FsNotification.getPrimaryFtpUrl()
        if (url == null) {
            Toast.makeText(requireContext(), R.string.running_summary_failed_to_get_ip_address, Toast.LENGTH_SHORT).show()
            return
        }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("FTP URL", url))
        Toast.makeText(requireContext(), getString(R.string.server_address_copied, url), Toast.LENGTH_SHORT).show()
    }

    private fun copyWebAddress() {
        val url = FsNotification.getWebCompanionUrl()
        if (url == null) {
            Toast.makeText(requireContext(), R.string.running_summary_failed_to_get_ip_address, Toast.LENGTH_SHORT).show()
            return
        }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Web URL", url))
        Toast.makeText(requireContext(), getString(R.string.server_address_copied, url), Toast.LENGTH_SHORT).show()
    }

    private fun onServerNotificationToggled() {
        val ctx = requireContext()
        if (NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            openNotificationSettings(ctx)
        } else if (Build.VERSION.SDK_INT >= 33 && canRequestPostNotifications()) {
            FsSettings.preferences().edit().putBoolean("post_notifications_requested", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), POST_NOTIF_REQ)
        } else {
            openNotificationSettings(ctx)
        }
    }

    @RequiresApi(33)
    private fun canRequestPostNotifications(): Boolean {
        if (!FsSettings.preferences().getBoolean("post_notifications_requested", false)) return true
        return shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openNotificationSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                )
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            )
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        if (requestCode == POST_NOTIF_REQ) {
            updateNotificationRow()
            updateQuickTileBadges()
        }
    }

    private fun summaryFor(intent: Intent): Int = when (intent.getIntExtra(FsService.EXTRA_FAILURE, FsService.FAILURE_NO_NETWORK)) {
        FsService.FAILURE_MOBILE_ONLY -> R.string.running_summary_failed_mobile_only
        FsService.FAILURE_PORT -> R.string.running_summary_failed_port
        else -> R.string.running_summary_failed_no_network
    }

    companion object {
        private const val POST_NOTIF_REQ = 16
        private const val FAILURE_SHOWN_MS = 10_000L
    }
}

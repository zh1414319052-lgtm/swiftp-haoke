// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import be.ppareit.swiftp.R

/**
 * Native RecyclerView-hosted server status dashboard card at the top of the main screen.
 * Keeps smooth single-container scrolling with zero nested scroll conflicts.
 */
class ServerDashboardPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : Preference(context, attrs, defStyleAttr) {

    interface Callbacks {
        fun onToggleServer(start: Boolean)
        fun onCopyFtpAddress()
        fun onCopyWebAddress()
        fun onOpenActiveClients()
        fun onOpenQr()
        fun onOpenTempGuest()
        fun onOpenHistory()
        fun onOpenTrash()
        fun onOpenClipboard()
        fun onOpenProfiles()
        fun onOpenHealth()
    }

    var callbacks: Callbacks? = null

    private var running: Boolean = false
    private var statusTitleText: String = context.getString(R.string.running_label)
    private var statusSubtitleText: String = context.getString(R.string.running_summary_stopped)
    private var ftpAddressText: String? = null
    private var webAddressText: String? = null
    private var liveMetricsText: String? = null

    init {
        layoutResource = R.layout.pref_server_dashboard
        isSelectable = false
        isPersistent = false
    }

    fun updateState(
        running: Boolean,
        statusTitle: String,
        statusSubtitle: String,
        ftpAddress: String?,
        webAddress: String?,
        liveMetrics: String?,
    ) {
        if (this.running == running
            && this.statusTitleText == statusTitle
            && this.statusSubtitleText == statusSubtitle
            && this.ftpAddressText == ftpAddress
            && this.webAddressText == webAddress
            && this.liveMetricsText == liveMetrics
        ) {
            return
        }
        this.running = running
        this.statusTitleText = statusTitle
        this.statusSubtitleText = statusSubtitle
        this.ftpAddressText = ftpAddress
        this.webAddressText = webAddress
        this.liveMetricsText = liveMetrics
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false

        val titleView = holder.findViewById(R.id.dash_status_title) as? TextView
        val subtitleView = holder.findViewById(R.id.dash_status_subtitle) as? TextView
        val powerSwitch = holder.findViewById(R.id.dash_power_switch) as? SwitchCompat
        val ftpView = holder.findViewById(R.id.dash_ftp_address) as? TextView
        val webView = holder.findViewById(R.id.dash_web_address) as? TextView
        val metricsView = holder.findViewById(R.id.dash_live_metrics) as? TextView

        titleView?.text = statusTitleText
        subtitleView?.text = statusSubtitleText

        if (powerSwitch != null) {
            powerSwitch.setOnCheckedChangeListener(null)
            powerSwitch.isChecked = running
            powerSwitch.setOnCheckedChangeListener { _, isChecked ->
                callbacks?.onToggleServer(isChecked)
            }
        }

        if (ftpView != null) {
            if (!ftpAddressText.isNullOrEmpty()) {
                ftpView.visibility = View.VISIBLE
                ftpView.text = ftpAddressText
                ftpView.setOnClickListener { callbacks?.onCopyFtpAddress() }
            } else {
                ftpView.visibility = View.GONE
            }
        }

        if (webView != null) {
            if (!webAddressText.isNullOrEmpty()) {
                webView.visibility = View.VISIBLE
                webView.text = webAddressText
                webView.setOnClickListener { callbacks?.onCopyWebAddress() }
            } else {
                webView.visibility = View.GONE
            }
        }

        if (metricsView != null) {
            if (!liveMetricsText.isNullOrEmpty()) {
                metricsView.visibility = View.VISIBLE
                metricsView.text = liveMetricsText
                metricsView.setOnClickListener { callbacks?.onOpenActiveClients() }
            } else {
                metricsView.visibility = View.GONE
            }
        }

        (holder.findViewById(R.id.dash_btn_qr) as? Button)?.setOnClickListener {
            callbacks?.onOpenQr()
        }
        (holder.findViewById(R.id.dash_btn_guest) as? Button)?.setOnClickListener {
            callbacks?.onOpenTempGuest()
        }
        (holder.findViewById(R.id.dash_btn_history) as? Button)?.setOnClickListener {
            callbacks?.onOpenHistory()
        }
        (holder.findViewById(R.id.dash_btn_trash) as? Button)?.setOnClickListener {
            callbacks?.onOpenTrash()
        }
        (holder.findViewById(R.id.dash_btn_clipboard) as? Button)?.setOnClickListener {
            callbacks?.onOpenClipboard()
        }
        (holder.findViewById(R.id.dash_btn_profiles) as? Button)?.setOnClickListener {
            callbacks?.onOpenProfiles()
        }
        (holder.findViewById(R.id.dash_btn_health) as? Button)?.setOnClickListener {
            callbacks?.onOpenHealth()
        }
    }
}

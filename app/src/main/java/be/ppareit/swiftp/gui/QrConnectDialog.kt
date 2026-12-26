// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import be.ppareit.swiftp.FsService
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.R
import be.ppareit.swiftp.users.UserStore
import be.ppareit.swiftp.utils.LocalNetwork
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Local offline QR code dialog + multi-interface IPv4/IPv6 URLs + desktop cheatsheet +
 * CLI / FileZilla XML copy helpers.
 */
object QrConnectDialog {

    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun show(context: Context) {
        showForCustomUrl(context, null, null)
    }

    @JvmStatic
    fun showForGuest(context: Context, username: String, password: String) {
        val primary = LocalNetwork.getAddress()
        if (primary == null) {
            Toast.makeText(context, R.string.running_summary_failed_to_get_ip_address, Toast.LENGTH_SHORT).show()
            return
        }
        val port = FsSettings.getPortNumber()
        val url = "ftp://${encodeCred(username)}:${encodeCred(password)}@${primary.hostAddress}:$port/"
        showForCustomUrl(context, url, context.getString(R.string.guest_qr_title, username))
    }

    private fun showForCustomUrl(context: Context, fixedUrl: String?, customTitle: String?) {
        val ipv4s = LocalNetwork.getAllAddresses()
        val ipv6s = LocalNetwork.getAllIpv6Addresses()
        if (fixedUrl == null && ipv4s.isEmpty() && ipv6s.isEmpty()) {
            Toast.makeText(context, R.string.running_summary_failed_to_get_ip_address, Toast.LENGTH_SHORT).show()
            return
        }

        val dp = context.resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * dp).toInt(), pad, pad)
        }
        scroll.addView(root)

        val qrImage = ImageView(context).apply {
            val size = (220 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (10 * dp).toInt()
            }
            setBackgroundColor(Color.WHITE)
            setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
        }
        val urlView = TextView(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(0, 0, 0, (8 * dp).toInt())
        }

        var currentUrl = fixedUrl ?: buildFtpUrl(includeCreds = false)
        fun updateQr(targetUrl: String) {
            currentUrl = targetUrl
            urlView.text = targetUrl
            renderQrAsync(targetUrl, (480).coerceAtLeast((220 * dp).toInt())) { bmp ->
                if (bmp != null) qrImage.setImageBitmap(bmp)
            }
        }

        root.addView(qrImage)
        root.addView(urlView)

        if (fixedUrl == null) {
            val group = RadioGroup(context).apply {
                orientation = RadioGroup.VERTICAL
            }
            val idFtp = View.generateViewId()
            val idCred = View.generateViewId()
            val idWeb = View.generateViewId()
            val rbFtp = RadioButton(context).apply {
                id = idFtp
                text = context.getString(R.string.qr_mode_ftp_only)
                isChecked = true
            }
            val rbCred = RadioButton(context).apply {
                id = idCred
                text = context.getString(R.string.qr_mode_ftp_with_creds)
            }
            group.addView(rbFtp)
            group.addView(rbCred)

            val webEnabled = FsService.isWebCompanionRunning() || FsSettings.isWebCompanionEnabled()
            val rbWeb = if (webEnabled) {
                RadioButton(context).apply {
                    id = idWeb
                    text = context.getString(R.string.qr_mode_web_ui)
                }.also { group.addView(it) }
            } else null

            group.setOnCheckedChangeListener { _, checkedId ->
                when (checkedId) {
                    idCred -> updateQr(buildFtpUrl(includeCreds = true))
                    idWeb -> updateQr(buildWebUrl())
                    else -> updateQr(buildFtpUrl(includeCreds = false))
                }
            }
            root.addView(group)

            // Action row: Copy URL / Copy CLI / Copy FileZilla XML
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (8 * dp).toInt() }
            }
            val btnCopy = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = context.getString(R.string.notification_copy_text)
                isAllCaps = false
                setOnClickListener { copyText(context, currentUrl, R.string.server_address_copied) }
            }
            val btnCli = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = context.getString(R.string.qr_copy_cli)
                isAllCaps = false
                setOnClickListener { copyText(context, buildCliCommand(), R.string.qr_cli_copied) }
            }
            val btnFz = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = context.getString(R.string.qr_copy_filezilla)
                isAllCaps = false
                setOnClickListener { copyText(context, buildFileZillaXml(), R.string.qr_filezilla_copied) }
            }
            actionRow.addView(btnCopy)
            actionRow.addView(btnCli)
            actionRow.addView(btnFz)
            root.addView(actionRow)

            // List all IPv4 + IPv6 endpoints
            val port = FsSettings.getPortNumber()
            val allEndpoints = buildList {
                ipv4s.forEach { add(FsNotification.formatFtpUrl(it, port)) }
                ipv6s.forEach { add(FsNotification.formatFtpUrl(it, port)) }
                if (webEnabled && ipv4s.isNotEmpty()) {
                    add("http://${ipv4s[0].hostAddress}:${FsSettings.getWebCompanionPort()}/")
                }
            }
            if (allEndpoints.size > 1) {
                root.addView(TextView(context).apply {
                    text = context.getString(R.string.qr_all_addresses_title) + "\n" +
                        allEndpoints.joinToString("\n")
                    textSize = 12.5f
                    setTextIsSelectable(true)
                    setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
                })
            }

            // Cross-platform cheatsheet
            root.addView(TextView(context).apply {
                text = context.getString(R.string.qr_cheatsheet_body)
                textSize = 12.5f
                setPadding(0, (6 * dp).toInt(), 0, 0)
            })
        }

        updateQr(currentUrl)

        val builder = AlertDialog.Builder(context)
            .setTitle(customTitle ?: context.getString(R.string.qr_dialog_title))
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
        if (fixedUrl != null) {
            builder.setNeutralButton(R.string.notification_copy_text) { _, _ ->
                copyText(context, currentUrl, R.string.server_address_copied)
            }
        }
        builder.show()
    }

    private fun buildFtpUrl(includeCreds: Boolean): String {
        val addr = LocalNetwork.getAddress() ?: LocalNetwork.getAllIpv6Addresses().firstOrNull()
        if (addr == null) return "-"
        val port = FsSettings.getPortNumber()
        val hostPart = FsNotification.formatFtpUrl(addr, port).removePrefix("ftp://")
        if (!includeCreds) return "ftp://$hostPart"
        val user = UserStore.users().firstOrNull { it.enabled }
        return if (user != null) {
            "ftp://${encodeCred(user.username)}:${encodeCred(user.password)}@$hostPart"
        } else {
            "ftp://anonymous@$hostPart"
        }
    }

    private fun buildWebUrl(): String {
        val addr = LocalNetwork.getAddress()
        val host = addr?.hostAddress ?: "127.0.0.1"
        return "http://$host:${FsSettings.getWebCompanionPort()}/"
    }

    private fun buildCliCommand(): String {
        val addr = LocalNetwork.getAddress()?.hostAddress ?: "192.168.1.2"
        val port = FsSettings.getPortNumber()
        val user = UserStore.users().firstOrNull { it.enabled }
        val u = user?.username ?: "anonymous"
        return "lftp -u $u -p $port $addr\n# or:\ncurl -u $u ftp://$addr:$port/"
    }

    private fun buildFileZillaXml(): String {
        val addr = LocalNetwork.getAddress()?.hostAddress ?: "192.168.1.2"
        val port = FsSettings.getPortNumber()
        val user = UserStore.users().firstOrNull { it.enabled }
        val u = xmlEscape(user?.username ?: "anonymous")
        val pBase64 = Base64.encodeToString((user?.password ?: "").toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val logonType = if (user != null) "1" else "0"
        return """<?xml version="1.0" encoding="UTF-8"?>
<FileZilla3 version="3.67.0">
  <Servers>
    <Server>
      <Host>${xmlEscape(addr)}</Host>
      <Port>$port</Port>
      <Protocol>0</Protocol>
      <Type>0</Type>
      <User>$u</User>
      <Pass encoding="base64">$pBase64</Pass>
      <Logontype>$logonType</Logontype>
      <EncodingType>UTF-8</EncodingType>
      <Name>Android FTP Server</Name>
    </Server>
  </Servers>
</FileZilla3>"""
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun encodeCred(s: String): String = try {
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    } catch (_: Exception) {
        s
    }

    private fun copyText(context: Context, text: String, toastRes: Int) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("SwiFTP", text))
        val msg = try {
            context.getString(toastRes, text)
        } catch (_: Exception) {
            context.getString(toastRes)
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    private fun renderQrAsync(content: String, sizePx: Int, callback: (Bitmap?) -> Unit) {
        Thread({
            val bmp = try {
                val hints = mapOf(
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                    EncodeHintType.MARGIN to 1,
                )
                val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
                val w = matrix.width
                val h = matrix.height
                val pixels = IntArray(w * h)
                for (y in 0 until h) {
                    val offset = y * w
                    for (x in 0 until w) {
                        pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                    }
                }
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                    setPixels(pixels, 0, w, 0, 0, w, h)
                }
            } catch (_: Exception) {
                null
            }
            mainHandler.post { callback(bmp) }
        }, "SwiFTP-QR").start()
    }
}

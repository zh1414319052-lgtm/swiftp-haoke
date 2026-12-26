// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import androidx.appcompat.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.FileProvider
import androidx.core.view.MenuProvider
import be.ppareit.swiftp.R
import be.ppareit.swiftp.utils.AppLanguageHelper
import be.ppareit.swiftp.utils.TransferHistoryStore
import be.ppareit.swiftp.utils.TransferMonitor
import be.ppareit.swiftp.utils.TransferRecord
import be.ppareit.swiftp.utils.Tv
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Structured transfer history & received-files inbox.
 * Tapping a received file lets the user open it, share it, or copy its path directly.
 */
class TransferHistoryActivity : AppCompatActivity() {

    private var filterMode = FILTER_ALL
    private lateinit var listContainer: LinearLayout
    private lateinit var btnAll: Button
    private lateinit var btnReceived: Button
    private lateinit var btnSent: Button

    override fun attachBaseContext(newBase: Context) {
        AppLanguageHelper.applyToDefaultLocale()
        super.attachBaseContext(AppLanguageHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.simple_list_screen_layout)
        AppToolbar.install(this)
        setTitle(R.string.history_title)

        val headerSlot = findViewById<LinearLayout>(R.id.screen_header_slot)
        listContainer = findViewById(R.id.screen_list_container)

        val dp = resources.displayMetrics.density
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt())
        }
        btnAll = makeFilterButton(R.string.history_filter_all) { filterMode = FILTER_ALL; refresh() }
        btnReceived = makeFilterButton(R.string.history_filter_received) { filterMode = FILTER_UPLOAD; refresh() }
        btnSent = makeFilterButton(R.string.history_filter_sent) { filterMode = FILTER_DOWNLOAD; refresh() }
        filterRow.addView(btnAll)
        filterRow.addView(btnReceived)
        filterRow.addView(btnSent)
        headerSlot.addView(filterRow)

        if (!Tv.isTv(this)) {
            addMenuProvider(object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(0, MENU_CLEAR, 10, R.string.history_clear)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (menuItem.itemId == MENU_CLEAR) {
                        TransferHistoryStore.clear()
                        refresh()
                        Toast.makeText(this@TransferHistoryActivity, R.string.history_cleared_toast, Toast.LENGTH_SHORT).show()
                        return true
                    }
                    return false
                }
            }, this)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun makeFilterButton(labelRes: Int, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return androidx.appcompat.widget.AppCompatButton(this).apply {
            setText(labelRes)
            isAllCaps = false
            textSize = 12.5f
            stateListAnimator = null
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (34 * dp).toInt(),
            ).apply { marginEnd = (8 * dp).toInt() }
            setOnClickListener { onClick() }
        }
    }

    private fun styleFilterPill(btn: Button, selected: Boolean) {
        if (selected) {
            btn.setBackgroundResource(R.drawable.bg_glacial_btn_primary)
            btn.setTextColor(android.graphics.Color.WHITE)
        } else {
            btn.setBackgroundResource(R.drawable.bg_glacial_btn_secondary)
            btn.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.glacial_primary))
        }
    }

    private fun refresh() {
        styleFilterPill(btnAll, filterMode == FILTER_ALL)
        styleFilterPill(btnReceived, filterMode == FILTER_UPLOAD)
        styleFilterPill(btnSent, filterMode == FILTER_DOWNLOAD)

        listContainer.removeAllViews()
        val all = TransferHistoryStore.listAll()
        val filtered = when (filterMode) {
            FILTER_UPLOAD -> all.filter { it.direction == TransferRecord.DIR_UPLOAD }
            FILTER_DOWNLOAD -> all.filter { it.direction == TransferRecord.DIR_DOWNLOAD }
            else -> all
        }

        val dp = resources.displayMetrics.density
        val inkPrimary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_primary)
        val inkSecondary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_secondary)
        val inkMuted = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_muted)
        if (filtered.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                setText(R.string.history_empty)
                setTextColor(inkSecondary)
                gravity = Gravity.CENTER
                setPadding((24 * dp).toInt(), (56 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
            })
            return
        }

        val sdf = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        for (rec in filtered) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_glacial_card_18)
                elevation = 1.5f * dp
                val p = (14 * dp).toInt()
                setPadding(p, (12 * dp).toInt(), p, (12 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            val dirTag = if (rec.direction == TransferRecord.DIR_UPLOAD) {
                getString(R.string.history_dir_received)
            } else {
                getString(R.string.history_dir_sent)
            }
            card.addView(TextView(this).apply {
                text = "[$dirTag · ${rec.protocol}] ${rec.fileName}"
                textSize = 14.5f
                setTextColor(inkPrimary)
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            val sec = String.format(Locale.US, "%.1fs", rec.durationMs / 1000.0)
            card.addView(TextView(this).apply {
                text = "${TransferMonitor.formatBytes(rec.sizeBytes)} · $sec · ${rec.username}@${rec.remoteIp} · ${sdf.format(Date(rec.timestampMs))}"
                textSize = 12f
                setTextColor(inkSecondary)
                setPadding(0, (4 * dp).toInt(), 0, (2 * dp).toInt())
            })
            card.addView(TextView(this).apply {
                text = rec.filePath
                textSize = 11.5f
                setTextColor(inkMuted)
            })
            card.setOnClickListener { showRecordActions(rec) }
            listContainer.addView(card)
        }
    }

    private fun showRecordActions(rec: TransferRecord) {
        val file = File(rec.filePath)
        val options = arrayOf(
            getString(R.string.history_action_open),
            getString(R.string.history_action_share),
            getString(R.string.history_action_copy_path),
        )
        AlertDialog.Builder(this)
            .setTitle(rec.fileName)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openFile(file)
                    1 -> shareFile(file)
                    2 -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Path", rec.filePath))
                        Toast.makeText(this, R.string.history_path_copied, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun isSafeShareableFile(file: File): Boolean {
        return try {
            val target = file.canonicalPath
            val dataDir = applicationInfo?.dataDir?.let { File(it).canonicalPath }
            if (dataDir != null && (target == dataDir || target.startsWith("$dataDir/"))) {
                return false
            }
            val filesPath = filesDir.canonicalPath
            val cachePath = cacheDir.canonicalPath
            target != filesPath && !target.startsWith("$filesPath/") &&
                target != cachePath && !target.startsWith("$cachePath/")
        } catch (_: Exception) {
            false
        }
    }

    private fun openFile(file: File) {
        if (!file.exists() || !isSafeShareableFile(file)) {
            Toast.makeText(this, R.string.history_file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val ext = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.history_no_viewer, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.history_file_missing, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareFile(file: File) {
        if (!file.exists() || !isSafeShareableFile(file)) {
            Toast.makeText(this, R.string.history_file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val ext = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.history_action_share)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.history_file_missing, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_UPLOAD = 1
        private const val FILTER_DOWNLOAD = 2
        private const val MENU_CLEAR = 2001
    }
}

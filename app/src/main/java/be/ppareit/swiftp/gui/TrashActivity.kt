// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.cardview.widget.CardView
import androidx.core.view.MenuProvider
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.R
import be.ppareit.swiftp.utils.AppLanguageHelper
import be.ppareit.swiftp.utils.TransferMonitor
import be.ppareit.swiftp.utils.TrashEntry
import be.ppareit.swiftp.utils.TrashManager
import be.ppareit.swiftp.utils.Tv
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Recycle bin screen for FTP/Web deletion protection (.SwiFTP_Trash).
 */
class TrashActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    override fun attachBaseContext(newBase: Context) {
        AppLanguageHelper.applyToDefaultLocale()
        super.attachBaseContext(AppLanguageHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.simple_list_screen_layout)
        AppToolbar.install(this)
        setTitle(R.string.trash_title)

        val headerSlot = findViewById<LinearLayout>(R.id.screen_header_slot)
        listContainer = findViewById(R.id.screen_list_container)

        val dp = resources.displayMetrics.density
        val toggleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glacial_card_18)
            elevation = 1.5f * dp
            val p = (14 * dp).toInt()
            setPadding(p, (12 * dp).toInt(), p, (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt())
            }
        }
        val sw = SwitchCompat(this).apply {
            text = getString(R.string.trash_protection_title)
            setTextColor(androidx.core.content.ContextCompat.getColor(this@TrashActivity, R.color.glacial_ink_primary))
            textSize = 14.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            isChecked = FsSettings.isTrashProtectionEnabled()
            setOnCheckedChangeListener { _, checked ->
                FsSettings.setTrashProtectionEnabled(checked)
            }
        }
        val desc = TextView(this).apply {
            text = getString(R.string.trash_protection_summary)
            textSize = 12.5f
            setTextColor(androidx.core.content.ContextCompat.getColor(this@TrashActivity, R.color.glacial_ink_secondary))
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }
        toggleBox.addView(sw)
        toggleBox.addView(desc)
        headerSlot.addView(toggleBox)

        if (!Tv.isTv(this)) {
            addMenuProvider(object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(0, MENU_EMPTY, 10, R.string.trash_empty_action)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (menuItem.itemId == MENU_EMPTY) {
                        confirmEmptyTrash()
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

    private fun confirmEmptyTrash() {
        AlertDialog.Builder(this)
            .setTitle(R.string.trash_empty_action)
            .setMessage(R.string.trash_empty_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                TrashManager.emptyTrash()
                refresh()
                Toast.makeText(this, R.string.trash_emptied_toast, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun refresh() {
        listContainer.removeAllViews()
        val entries = TrashManager.listEntries()
        val dp = resources.displayMetrics.density
        if (entries.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                setText(R.string.trash_empty_state)
                gravity = Gravity.CENTER
                setPadding((24 * dp).toInt(), (48 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
                alpha = 0.7f
            })
            return
        }

        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        for (entry in entries) {
            listContainer.addView(buildEntryCard(entry, sdf, dp))
        }
    }

    private fun buildEntryCard(entry: TrashEntry, sdf: SimpleDateFormat, dp: Float): LinearLayout {
        val inkPrimary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_primary)
        val inkSecondary = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_ink_secondary)
        val pri = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_primary)
        val danger = androidx.core.content.ContextCompat.getColor(this, R.color.glacial_danger)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glacial_card_18)
            elevation = 1.5f * dp
            val p = (14 * dp).toInt()
            setPadding(p, (12 * dp).toInt(), p, (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        val prefix = if (entry.isDirectory) "📁 " else "📄 "
        body.addView(TextView(this).apply {
            text = prefix + entry.name
            textSize = 14.5f
            setTextColor(inkPrimary)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        body.addView(TextView(this).apply {
            text = "${TransferMonitor.formatBytes(entry.sizeBytes)} · ${sdf.format(Date(entry.deletedAtMs))}\n${entry.originalPath}"
            textSize = 12f
            setTextColor(inkSecondary)
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(androidx.appcompat.widget.AppCompatButton(this).apply {
            setText(R.string.trash_restore_btn)
            isAllCaps = false
            textSize = 12.5f
            stateListAnimator = null
            setBackgroundResource(R.drawable.bg_glacial_btn_secondary)
            setTextColor(pri)
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (36 * dp).toInt(),
            ).apply { marginEnd = (8 * dp).toInt() }
            setOnClickListener {
                val restored = TrashManager.restore(entry.id)
                if (restored != null) {
                    Toast.makeText(
                        this@TrashActivity,
                        getString(R.string.trash_restored_toast, restored.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    Toast.makeText(this@TrashActivity, R.string.trash_restore_failed, Toast.LENGTH_SHORT).show()
                }
                refresh()
            }
        })
        actions.addView(androidx.appcompat.widget.AppCompatButton(this).apply {
            setText(R.string.trash_delete_forever_btn)
            isAllCaps = false
            textSize = 12.5f
            stateListAnimator = null
            setBackgroundResource(R.drawable.bg_glacial_row_ripple)
            setTextColor(danger)
            setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (36 * dp).toInt(),
            )
            setOnClickListener {
                TrashManager.deletePermanently(entry.id)
                refresh()
            }
        })
        body.addView(actions)
        return body
    }

    companion object {
        private const val MENU_EMPTY = 3001
    }
}

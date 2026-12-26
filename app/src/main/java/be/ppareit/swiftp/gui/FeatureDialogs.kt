// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import androidx.appcompat.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import be.ppareit.swiftp.FsService
import be.ppareit.swiftp.R
import be.ppareit.swiftp.server.UserPermission
import be.ppareit.swiftp.users.TempGuest
import be.ppareit.swiftp.users.TempGuestStore
import be.ppareit.swiftp.users.UserStore
import be.ppareit.swiftp.utils.ChrootPicker
import be.ppareit.swiftp.utils.LanClipboardStore
import be.ppareit.swiftp.utils.SceneProfileManager
import be.ppareit.swiftp.utils.TransferMonitor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Compact, native Material dialogs for Active Clients (kick), Temporary Guest Share,
 * LAN Text Clipboard, and Scene Profiles.
 */
object FeatureDialogs {

    @JvmStatic
    fun showActiveClientsDialog(context: Context) {
        val clients = TransferMonitor.activeClients()
        if (clients.isEmpty()) {
            AlertDialog.Builder(context)
                .setTitle(R.string.clients_dialog_title)
                .setMessage(R.string.clients_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val labels = clients.map { c ->
            val filePart = if (c.currentFile.isNotEmpty()) "\n${c.direction}: ${c.currentFile}" else ""
            "[${c.protocol}] ${c.username}@${c.remoteIp} · ${TransferMonitor.formatBytes(c.bytesTransferred)}$filePart"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.clients_dialog_title_count, clients.size))
            .setItems(labels) { _, which ->
                val chosen = clients[which]
                AlertDialog.Builder(context)
                    .setTitle(R.string.clients_kick_title)
                    .setMessage(context.getString(R.string.clients_kick_confirm, chosen.username, chosen.remoteIp))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.clients_kick_action) { _, _ ->
                        TransferMonitor.kickClient(chosen.id)
                        Toast.makeText(context, R.string.clients_kicked_toast, Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    @JvmStatic
    fun showTempGuestDialog(context: Context) {
        val dp = context.resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * dp).toInt(), pad, pad)
        }
        scroll.addView(root)

        val guests = TempGuestStore.activeGuests()
        if (guests.isEmpty()) {
            root.addView(TextView(context).apply {
                text = context.getString(R.string.guest_empty_hint)
                setPadding(0, 0, 0, (10 * dp).toInt())
            })
        } else {
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            for (g in guests) {
                val expiryText = buildGuestSummary(context, g, sdf)
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, (6 * dp).toInt(), 0, (8 * dp).toInt())
                }
                card.addView(TextView(context).apply {
                    text = "${g.username} / ${g.password}\n$expiryText"
                    setTextIsSelectable(true)
                    textSize = 13.5f
                })
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                    text = context.getString(R.string.dashboard_btn_qr)
                    isAllCaps = false
                    setOnClickListener { QrConnectDialog.showForGuest(context, g.username, g.password) }
                })
                row.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                    text = context.getString(R.string.guest_copy_creds)
                    isAllCaps = false
                    setOnClickListener {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val info = "${FsNotification.getPrimaryFtpUrl() ?: ""}\n${g.username} / ${g.password}".trim()
                        cm?.setPrimaryClip(ClipData.newPlainText("Guest FTP", info))
                        Toast.makeText(context, R.string.guest_copied_toast, Toast.LENGTH_SHORT).show()
                    }
                })
                row.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                    text = context.getString(R.string.guest_revoke)
                    isAllCaps = false
                    setOnClickListener {
                        TempGuestStore.revoke(g.id)
                        FsService.checkUsersAvailable()
                        Toast.makeText(context, R.string.guest_revoked_toast, Toast.LENGTH_SHORT).show()
                    }
                })
                card.addView(row)
                root.addView(card)
            }
        }

        AlertDialog.Builder(context)
            .setTitle(R.string.guest_dialog_title)
            .setView(scroll)
            .setPositiveButton(R.string.guest_create_btn) { _, _ -> showCreateTempGuestDialog(context) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildGuestSummary(context: Context, g: TempGuest, sdf: SimpleDateFormat): String {
        val perm = when (g.accessPermission()) {
            UserPermission.READ_ONLY -> context.getString(R.string.user_perm_read_only)
            UserPermission.UPLOAD_ONLY -> context.getString(R.string.user_perm_upload_only)
            UserPermission.READ_WRITE -> context.getString(R.string.user_perm_read_write)
        }
        val scope = g.chroot.ifEmpty { context.getString(R.string.chroot_all_allowed_folders) }
        val limit = when {
            g.maxTransfers == 1 -> context.getString(R.string.guest_expiry_oneshot)
            g.expireOnStop -> context.getString(R.string.guest_expiry_until_stop)
            g.expiresAtMs > 0L -> context.getString(R.string.guest_expires_at, sdf.format(Date(g.expiresAtMs)))
            else -> ""
        }
        return "$perm · $limit\n$scope"
    }

    private fun showCreateTempGuestDialog(context: Context) {
        val dp = context.resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * dp).toInt(), pad, pad)
        }

        var selectedChroot = UserStore.ALL_ALLOWED_FOLDERS
        val folderBtn = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = context.getString(R.string.guest_folder_all)
            isAllCaps = false
        }
        folderBtn.setOnClickListener {
            val picker = ChrootPicker()
            picker.setOnTextEventListener { path ->
                selectedChroot = path
                folderBtn.text = path
            }
            picker.showFolderPicker(selectedChroot, null, context)
        }

        val permSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    context.getString(R.string.user_perm_read_only),
                    context.getString(R.string.user_perm_upload_only),
                    context.getString(R.string.user_perm_read_write),
                ),
            )
        }
        val expirySpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    context.getString(R.string.guest_expiry_15m),
                    context.getString(R.string.guest_expiry_1h),
                    context.getString(R.string.guest_expiry_until_stop),
                    context.getString(R.string.guest_expiry_oneshot),
                ),
            )
        }

        container.addView(TextView(context).apply { text = context.getString(R.string.chroot_label) })
        container.addView(folderBtn)
        container.addView(TextView(context).apply { text = context.getString(R.string.user_perm_title) })
        container.addView(permSpinner)
        container.addView(TextView(context).apply { text = context.getString(R.string.guest_expiry_label) })
        container.addView(expirySpinner)

        AlertDialog.Builder(context)
            .setTitle(R.string.guest_create_btn)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.guest_generate_now) { _, _ ->
                val perm = when (permSpinner.selectedItemPosition) {
                    1 -> UserPermission.UPLOAD_ONLY
                    2 -> UserPermission.READ_WRITE
                    else -> UserPermission.READ_ONLY
                }
                val durationMin: Int
                val expireOnStop: Boolean
                val maxTransfers: Int
                when (expirySpinner.selectedItemPosition) {
                    0 -> { durationMin = 15; expireOnStop = false; maxTransfers = 0 }
                    1 -> { durationMin = 60; expireOnStop = false; maxTransfers = 0 }
                    2 -> { durationMin = 0; expireOnStop = true; maxTransfers = 0 }
                    else -> { durationMin = 60; expireOnStop = false; maxTransfers = 1 }
                }
                val guest = TempGuestStore.createGuest(
                    selectedChroot, perm, durationMin, expireOnStop, maxTransfers
                )
                FsService.checkUsersAvailable()
                QrConnectDialog.showForGuest(context, guest.username, guest.password)
            }
            .show()
    }

    @JvmStatic
    fun showLanClipboardDialog(context: Context) {
        val dp = context.resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * dp).toInt(), pad, pad)
        }
        scroll.addView(root)

        val input = EditText(context).apply {
            hint = context.getString(R.string.clipboard_input_hint)
            minLines = 2
            maxLines = 5
        }
        root.addView(input)

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val notesContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderNotes() {
            notesContainer.removeAllViews()
            val notes = LanClipboardStore.listNotes()
            if (notes.isEmpty()) {
                notesContainer.addView(TextView(context).apply {
                    text = context.getString(R.string.clipboard_empty)
                    setPadding(0, (10 * dp).toInt(), 0, 0)
                })
                return
            }
            for (note in notes) {
                val relTime = DateUtils.getRelativeTimeSpanString(note.timestampMs)
                val itemBox = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
                }
                itemBox.addView(TextView(context).apply {
                    text = "${note.sender} · $relTime"
                    textSize = 11.5f
                    alpha = 0.7f
                })
                itemBox.addView(TextView(context).apply {
                    text = note.text
                    textSize = 14f
                    setTextIsSelectable(true)
                })
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                    text = context.getString(R.string.clipboard_copy_btn)
                    isAllCaps = false
                    setOnClickListener {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("LAN Note", note.text))
                        Toast.makeText(context, R.string.clipboard_copied_toast, Toast.LENGTH_SHORT).show()
                    }
                })
                row.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                    text = context.getString(R.string.delete)
                    isAllCaps = false
                    setOnClickListener {
                        LanClipboardStore.deleteNote(note.id)
                        renderNotes()
                    }
                })
                itemBox.addView(row)
                notesContainer.addView(itemBox)
            }
        }

        btnRow.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = context.getString(R.string.clipboard_send_btn)
            isAllCaps = false
            setOnClickListener {
                val txt = input.text.toString().trim()
                if (txt.isNotEmpty()) {
                    LanClipboardStore.addNote(txt, android.os.Build.MODEL)
                    input.setText("")
                    renderNotes()
                }
            }
        })
        btnRow.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = context.getString(R.string.clipboard_paste_phone)
            isAllCaps = false
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip
                val txt = if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0).coerceToText(context)?.toString() ?: ""
                } else ""
                if (txt.isNotBlank()) {
                    LanClipboardStore.addNote(txt, android.os.Build.MODEL)
                    renderNotes()
                    Toast.makeText(context, R.string.clipboard_sent_toast, Toast.LENGTH_SHORT).show()
                }
            }
        })
        root.addView(btnRow)
        root.addView(notesContainer)
        renderNotes()

        AlertDialog.Builder(context)
            .setTitle(R.string.clipboard_dialog_title)
            .setView(scroll)
            .setNeutralButton(R.string.clipboard_clear_all) { _, _ ->
                LanClipboardStore.clear()
                Toast.makeText(context, R.string.clipboard_cleared_toast, Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    @JvmStatic
    fun showSceneProfilesDialog(context: Context, onApplied: Runnable?) {
        val profiles = SceneProfileManager.allProfiles(context)
        val labels = profiles.map { p ->
            val perm = when (UserPermission.fromId(p.userPermission)) {
                UserPermission.READ_ONLY -> context.getString(R.string.user_perm_read_only)
                UserPermission.UPLOAD_ONLY -> context.getString(R.string.user_perm_upload_only)
                UserPermission.READ_WRITE -> context.getString(R.string.user_perm_read_write)
            }
            val webTag = if (p.webCompanion) " · Web" else ""
            "${p.name} ($perm$webTag)"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(R.string.profiles_dialog_title)
            .setItems(labels) { _, which ->
                val chosen = profiles[which]
                SceneProfileManager.applyProfile(chosen)
                Toast.makeText(
                    context,
                    context.getString(R.string.profiles_applied_toast, chosen.name),
                    Toast.LENGTH_SHORT,
                ).show()
                onApplied?.run()
            }
            .setNeutralButton(R.string.profiles_save_current) { _, _ ->
                val nameInput = EditText(context).apply {
                    hint = context.getString(R.string.profiles_name_hint)
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                AlertDialog.Builder(context)
                    .setTitle(R.string.profiles_save_current)
                    .setView(nameInput)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save) { _, _ ->
                        val name = nameInput.text.toString().trim()
                        if (name.isNotEmpty()) {
                            SceneProfileManager.saveCurrentAsProfile(name)
                            Toast.makeText(
                                context,
                                context.getString(R.string.profiles_saved_toast, name),
                                Toast.LENGTH_SHORT,
                            ).show()
                            onApplied?.run()
                        }
                    }
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

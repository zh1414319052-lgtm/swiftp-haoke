// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.content.Intent
import be.ppareit.swiftp.App
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

/**
 * Bidirectional LAN plain-text & link clipboard shared between the phone app and companion Web UI.
 */
data class ClipboardNote(
    val id: String = "",
    val text: String = "",
    val sender: String = "",
    val timestampMs: Long = 0L,
)

object LanClipboardStore {

    const val ACTION_CLIPBOARD_UPDATED = "be.ppareit.swiftp.LAN_CLIPBOARD_UPDATED"
    private const val FILE_NAME = "lan_clipboard.json"
    private const val MAX_NOTES = 50
    private const val MAX_TEXT_CHARS = 16_384

    private val gson = Gson()
    private val lock = Any()

    @JvmStatic
    fun addNote(rawText: String, sender: String): ClipboardNote? {
        val text = rawText.trim()
        if (text.isEmpty()) return null
        val clipped = if (text.length > MAX_TEXT_CHARS) text.substring(0, MAX_TEXT_CHARS) else text
        val note = ClipboardNote(
            id = UUID.randomUUID().toString().substring(0, 8),
            text = clipped,
            sender = sender.ifBlank { "Device" },
            timestampMs = System.currentTimeMillis(),
        )
        synchronized(lock) {
            val list = loadRaw().toMutableList()
            list.add(0, note)
            while (list.size > MAX_NOTES) list.removeAt(list.size - 1)
            saveRaw(list)
        }
        notifyUpdated()
        return note
    }

    @JvmStatic
    fun listNotes(): List<ClipboardNote> = synchronized(lock) { loadRaw() }

    @JvmStatic
    fun deleteNote(id: String) {
        synchronized(lock) {
            saveRaw(loadRaw().filterNot { it.id == id })
        }
        notifyUpdated()
    }

    @JvmStatic
    fun clear() {
        synchronized(lock) { saveRaw(emptyList()) }
        notifyUpdated()
    }

    private fun file(): File = File(App.getAppContext().filesDir, FILE_NAME)

    private fun loadRaw(): List<ClipboardNote> {
        val f = file()
        if (!f.exists()) return emptyList()
        return try {
            val type = object : TypeToken<List<ClipboardNote>>() {}.type
            gson.fromJson<List<ClipboardNote>>(f.readText(Charsets.UTF_8), type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRaw(list: List<ClipboardNote>) {
        try {
            file().writeText(gson.toJson(list), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    private fun notifyUpdated() {
        try {
            val ctx = App.getAppContext()
            ctx.sendBroadcast(Intent(ACTION_CLIPBOARD_UPDATED).setPackage(ctx.packageName))
        } catch (_: Exception) {
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.os.Environment
import android.util.Log
import be.ppareit.swiftp.App
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.MediaUpdater
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Soft-delete recycle bin protecting users from accidental permanent FTP/Web DELE & RMD.
 * Moves deleted files/folders into `<storage_root>/.SwiFTP_Trash` so they remain on the
 * same filesystem (instant atomic move) and can be restored from the app at any time.
 */
data class TrashEntry(
    val id: String = "",
    val name: String = "",
    val originalPath: String = "",
    val trashPath: String = "",
    val deletedAtMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val isDirectory: Boolean = false,
)

object TrashManager {

    private const val TAG = "TrashManager"
    const val TRASH_DIR_NAME = ".SwiFTP_Trash"
    private const val INDEX_FILE = "trash_index.json"
    private val gson = Gson()
    private val lock = Any()

    @JvmStatic
    fun isInsideTrash(file: File?): Boolean {
        if (file == null) return false
        val path = try {
            file.canonicalPath
        } catch (_: IOException) {
            file.absolutePath
        }
        return path.contains("/$TRASH_DIR_NAME/") || path.endsWith("/$TRASH_DIR_NAME")
    }

    /**
     * Moves [target] into the recycle bin when deletion protection is enabled.
     * Returns true if safely trashed; false if caller should fall back to normal delete.
     */
    @JvmStatic
    fun moveToTrash(target: File): Boolean {
        if (!FsSettings.isTrashProtectionEnabled()) return false
        if (!target.exists() || isInsideTrash(target)) return false
        val canonical = try {
            target.canonicalFile
        } catch (_: IOException) {
            target.absoluteFile
        }
        val trashDir = resolveTrashDirFor(canonical) ?: return false
        if (!trashDir.exists() && !trashDir.mkdirs()) {
            Log.w(TAG, "Unable to create trash directory: $trashDir")
            return false
        }

        val id = UUID.randomUUID().toString().substring(0, 8)
        val safeName = canonical.name.replace('/', '_')
        val dest = File(trashDir, "${System.currentTimeMillis()}_${id}_$safeName")
        val sizeBytes = computeSize(canonical)
        val isDir = canonical.isDirectory

        val moved = canonical.renameTo(dest)
                || (if (isDir) FileUtil.renameFolder(canonical, dest) else FileUtil.moveFile(canonical, dest))
        if (!moved && (!dest.exists() || canonical.exists())) {
            Log.w(TAG, "Failed moving $canonical to trash $dest")
            return false
        }

        val entry = TrashEntry(
            id = id,
            name = canonical.name,
            originalPath = canonical.absolutePath,
            trashPath = dest.absolutePath,
            deletedAtMs = System.currentTimeMillis(),
            sizeBytes = sizeBytes,
            isDirectory = isDir,
        )
        synchronized(lock) {
            val entries = loadRaw().toMutableList()
            entries.add(0, entry)
            saveRaw(entries)
        }
        MediaUpdater.notifyFileDeleted(canonical.absolutePath)
        return true
    }

    @JvmStatic
    fun listEntries(): List<TrashEntry> = synchronized(lock) {
        val raw = loadRaw()
        val alive = raw.filter { File(it.trashPath).exists() }
        if (alive.size != raw.size) {
            saveRaw(alive)
        }
        alive.sortedByDescending { it.deletedAtMs }
    }

    @JvmStatic
    fun restore(entryId: String): File? = synchronized(lock) {
        val entries = loadRaw().toMutableList()
        val idx = entries.indexOfFirst { it.id == entryId }
        if (idx < 0) return null
        val entry = entries[idx]
        val src = File(entry.trashPath)
        if (!src.exists()) {
            entries.removeAt(idx)
            saveRaw(entries)
            return null
        }

        var dest = File(entry.originalPath)
        dest.parentFile?.mkdirs()
        if (dest.exists()) {
            dest = uniqueRestoreTarget(dest)
        }
        val moved = src.renameTo(dest)
                || (if (entry.isDirectory) FileUtil.renameFolder(src, dest) else FileUtil.moveFile(src, dest))
        if (!moved && (!dest.exists() || src.exists())) {
            return null
        }
        entries.removeAt(idx)
        saveRaw(entries)
        if (!entry.isDirectory) {
            MediaUpdater.notifyFileCreated(dest.absolutePath)
        }
        dest
    }

    @JvmStatic
    fun deletePermanently(entryId: String): Boolean = synchronized(lock) {
        val entries = loadRaw().toMutableList()
        val idx = entries.indexOfFirst { it.id == entryId }
        if (idx < 0) return false
        val entry = entries[idx]
        val file = File(entry.trashPath)
        val ok = !file.exists() || deleteRecursive(file)
        if (ok) {
            entries.removeAt(idx)
            saveRaw(entries)
        }
        ok
    }

    @JvmStatic
    fun emptyTrash(): Int = synchronized(lock) {
        val entries = loadRaw()
        var removed = 0
        val remaining = mutableListOf<TrashEntry>()
        for (entry in entries) {
            val file = File(entry.trashPath)
            if (!file.exists() || deleteRecursive(file)) {
                removed++
            } else {
                remaining.add(entry)
            }
        }
        saveRaw(remaining)
        removed
    }

    private fun resolveTrashDirFor(file: File): File? {
        val path = file.absolutePath
        for (vol in AllFilesVolumes.available()) {
            val volPath = vol.path.trimEnd('/')
            if (path == volPath || path.startsWith("$volPath/")) {
                return File(volPath, TRASH_DIR_NAME)
            }
        }
        val primary = Environment.getExternalStorageDirectory()
        if (primary != null && primary.isDirectory) {
            val primaryPath = primary.absolutePath.trimEnd('/')
            if (path == primaryPath || path.startsWith("$primaryPath/")) {
                return File(primary, TRASH_DIR_NAME)
            }
        }
        return file.parentFile?.let { File(it, TRASH_DIR_NAME) }
    }

    private fun uniqueRestoreTarget(dest: File): File {
        val parent = dest.parentFile ?: return dest
        val name = dest.name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = File(parent, "${base}_restored_${i}$ext")
            if (!candidate.exists()) return candidate
            i++
        }
    }

    private fun computeSize(file: File): Long {
        if (!file.exists()) return 0L
        if (!file.isDirectory) return file.length()
        var total = 0L
        val children = file.listFiles() ?: return 0L
        for (child in children) {
            total += computeSize(child)
        }
        return total
    }

    private fun deleteRecursive(file: File): Boolean {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursive(it) }
        }
        return file.delete() || !file.exists()
    }

    private fun indexFile(): File = File(App.getAppContext().filesDir, INDEX_FILE)

    private fun loadRaw(): List<TrashEntry> {
        val file = indexFile()
        if (!file.exists()) return emptyList()
        return try {
            val type = object : TypeToken<List<TrashEntry>>() {}.type
            gson.fromJson<List<TrashEntry>>(file.readText(Charsets.UTF_8), type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRaw(entries: List<TrashEntry>) {
        try {
            indexFile().writeText(gson.toJson(entries), Charsets.UTF_8)
        } catch (e: IOException) {
            Log.w(TAG, "Failed saving trash index", e)
        }
    }
}

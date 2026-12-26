// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import be.ppareit.swiftp.FsSettings
import java.io.File
import java.util.Locale

/**
 * Configurable visibility filter hiding dot-files, Android system directories,
 * the recycle bin folder, or user-specified filename/folder patterns from FTP/Web clients.
 */
object PathFilter {

    @JvmStatic
    fun isHiddenName(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        if (name == TrashManager.TRASH_DIR_NAME) return true
        if (FsSettings.isHideDotFilesEnabled() && name.startsWith(".")) return true
        if (FsSettings.isHideAndroidDirEnabled() && name.equals("Android", ignoreCase = true)) {
            return true
        }
        val patterns = FsSettings.getExcludedPatterns()
        if (patterns.isEmpty()) return false
        val lower = name.lowercase(Locale.ROOT)
        for (raw in patterns) {
            val pattern = raw.trim().lowercase(Locale.ROOT)
            if (pattern.isEmpty()) continue
            if (matchesGlob(lower, pattern)) return true
        }
        return false
    }

    @JvmStatic
    fun isPathHidden(file: File?): Boolean {
        if (file == null) return false
        val path = file.path
        if (path.contains("/${TrashManager.TRASH_DIR_NAME}") || file.name == TrashManager.TRASH_DIR_NAME) {
            return true
        }
        if (isHiddenName(file.name)) return true
        val hideDot = FsSettings.isHideDotFilesEnabled()
        val hideAndroid = FsSettings.isHideAndroidDirEnabled()
        val patterns = FsSettings.getExcludedPatterns()
        if (!hideDot && !hideAndroid && patterns.isEmpty()) return false

        // Inspect relative path segments inside /storage/... so filtering applies consistently
        val segments = path.split('/')
        for (i in segments.indices) {
            val seg = segments[i]
            if (seg.isEmpty() || seg == "storage" || seg == "emulated" || seg == "0") continue
            if (hideDot && seg.startsWith(".")) return true
            if (hideAndroid && seg.equals("Android", ignoreCase = true)) return true
            if (patterns.isNotEmpty()) {
                val lower = seg.lowercase(Locale.ROOT)
                for (raw in patterns) {
                    val p = raw.trim().lowercase(Locale.ROOT)
                    if (p.isNotEmpty() && matchesGlob(lower, p)) return true
                }
            }
        }
        return false
    }

    private fun matchesGlob(text: String, pattern: String): Boolean {
        if (!pattern.contains("*")) return text == pattern
        if (pattern.startsWith("*") && pattern.endsWith("*") && pattern.length > 2) {
            return text.contains(pattern.substring(1, pattern.length - 1))
        }
        if (pattern.startsWith("*")) {
            return text.endsWith(pattern.substring(1))
        }
        if (pattern.endsWith("*")) {
            return text.startsWith(pattern.substring(0, pattern.length - 1))
        }
        val regex = Regex("^" + Regex.escape(pattern).replace("\\*", ".*") + "$")
        return regex.matches(text)
    }
}

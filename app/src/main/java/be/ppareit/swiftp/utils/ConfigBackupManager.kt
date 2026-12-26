// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.content.Context
import android.net.Uri
import be.ppareit.swiftp.FsService
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.KeepAwake
import be.ppareit.swiftp.gui.ThemeSetting
import be.ppareit.swiftp.server.UserPermission
import be.ppareit.swiftp.users.FtpUser
import be.ppareit.swiftp.users.UserStore
import com.google.gson.GsonBuilder
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * User-initiated local JSON configuration backup & restore over Android SAF.
 * Strict schema v1 + 1 MB limit + explicit whitelist + optional password redaction.
 */
object ConfigBackupManager {

    private const val SCHEMA_VERSION = 1
    private const val MAX_BYTES = 1024 * 1024
    private val gson = GsonBuilder().setPrettyPrinting().create()

    data class BackupUser(
        val username: String = "",
        val password: String? = null,
        val chroot: String = "",
        val permission: String = UserPermission.READ_WRITE.id,
        val enabled: Boolean = true,
    )

    data class BackupPayload(
        val schemaVersion: Int = SCHEMA_VERSION,
        val exportedAtMs: Long = 0L,
        val passwordsIncluded: Boolean = false,
        val portNum: Int = 2121,
        val portRangePasvLow: Int = 0,
        val portRangePasvHigh: Int = 0,
        val portNumImplicit: Int = 2122,
        val externalPasvHost: String = "",
        val filenameEncoding: String = "UTF-8",
        val keepAwake: String = KeepAwake.NEVER.value,
        val theme: String = ThemeSetting.SYSTEM,
        val allowAnonymous: Boolean = false,
        val anonMaxCon: Int = 1,
        val enableLogging: Boolean = false,
        val enableTrashProtection: Boolean = false,
        val autoMediaScan: Boolean = true,
        val transferSpeedLimitKbps: Int = 0,
        val hideDotFiles: Boolean = false,
        val hideAndroidDir: Boolean = false,
        val excludedPatterns: String = "",
        val idleAutoStopMinutes: Int = 0,
        val autoStopOnNetworkChange: Boolean = false,
        val startOnBoot: Boolean = false,
        val connectionAlertMode: String = "off",
        val enableWebCompanion: Boolean = false,
        val webCompanionPort: Int = 8080,
        val denyUntilAllowed: Boolean = false,
        val denyOnFailedLogins: Boolean = false,
        val disableBanner: Boolean = false,
        val disableFeat: Boolean = false,
        val disableSyst: Boolean = false,
        val users: List<BackupUser> = emptyList(),
    )

    data class Result(val ok: Boolean, val userCount: Int = 0, val passwordsRestored: Boolean = false, val error: String? = null)

    @JvmStatic
    fun exportToUri(context: Context, uri: Uri, includePasswords: Boolean): Result {
        return try {
            val sp = FsSettings.preferences()
            val users = UserStore.users().map { u ->
                BackupUser(
                    username = u.username,
                    password = if (includePasswords) u.password else null,
                    chroot = u.chroot,
                    permission = u.permission,
                    enabled = u.enabled,
                )
            }
            val payload = BackupPayload(
                schemaVersion = SCHEMA_VERSION,
                exportedAtMs = System.currentTimeMillis(),
                passwordsIncluded = includePasswords,
                portNum = FsSettings.getPortNumber(),
                portRangePasvLow = FsSettings.getPortRangeLow(),
                portRangePasvHigh = FsSettings.getPortRangeHigh(),
                portNumImplicit = FsSettings.getPortNumberImplicit(),
                externalPasvHost = FsSettings.getExternalPasvHost(),
                filenameEncoding = FsSettings.getDefaultEncoding(),
                keepAwake = sp.getString(KeepAwake.KEY, KeepAwake.NEVER.value) ?: KeepAwake.NEVER.value,
                theme = sp.getString(ThemeSetting.KEY, ThemeSetting.SYSTEM) ?: ThemeSetting.SYSTEM,
                allowAnonymous = FsSettings.allowAnonymous(),
                anonMaxCon = FsSettings.getAnonMaxConNumber(),
                enableLogging = FsSettings.isLoggingEnabled(),
                enableTrashProtection = FsSettings.isTrashProtectionEnabled(),
                autoMediaScan = FsSettings.isAutoMediaScanEnabled(),
                transferSpeedLimitKbps = FsSettings.getTransferSpeedLimitKbps(),
                hideDotFiles = FsSettings.isHideDotFilesEnabled(),
                hideAndroidDir = FsSettings.isHideAndroidDirEnabled(),
                excludedPatterns = FsSettings.getExcludedPatternsRaw(),
                idleAutoStopMinutes = FsSettings.getIdleAutoStopMinutes(),
                autoStopOnNetworkChange = FsSettings.isAutoStopOnNetworkChangeEnabled(),
                startOnBoot = FsSettings.isStartOnBootEnabled(),
                connectionAlertMode = FsSettings.getConnectionAlertMode(),
                enableWebCompanion = FsSettings.isWebCompanionEnabled(),
                webCompanionPort = FsSettings.getWebCompanionPort(),
                denyUntilAllowed = FsSettings.isDenyUntilAllowed(),
                denyOnFailedLogins = FsSettings.isDenyOnFailedLogins(),
                disableBanner = FsSettings.isBannerDisabled(),
                disableFeat = FsSettings.isFeatDisabled(),
                disableSyst = FsSettings.isSystDisabled(),
                users = users,
            )
            val json = gson.toJson(payload)
            context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                os.write(json.toByteArray(Charsets.UTF_8))
            } ?: throw IOException("Cannot open output stream")
            Result(ok = true, userCount = users.size, passwordsRestored = includePasswords)
        } catch (e: Exception) {
            Result(ok = false, error = e.message)
        }
    }

    @JvmStatic
    fun importFromUri(context: Context, uri: Uri): Result {
        return try {
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { ins ->
                val baos = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_BYTES) throw IOException("Backup file exceeds 1 MB limit")
                    baos.write(buf, 0, n)
                }
                baos.toByteArray()
            } ?: throw IOException("Cannot open backup file")

            val payload = gson.fromJson(String(rawBytes, Charsets.UTF_8), BackupPayload::class.java)
                ?: throw IOException("Invalid JSON")
            if (payload.schemaVersion != SCHEMA_VERSION) {
                throw IOException("Unsupported backup schema version: ${payload.schemaVersion}")
            }

            val port = payload.portNum.coerceIn(1, 65535)
            val pasvLow = if (payload.portRangePasvLow == 0) 0 else payload.portRangePasvLow.coerceIn(1024, 65535)
            val pasvHigh = if (payload.portRangePasvHigh == 0) 0 else payload.portRangePasvHigh.coerceIn(1024, 65535)
            val impPort = payload.portNumImplicit.coerceIn(1, 65535)
            val webPort = payload.webCompanionPort.coerceIn(1024, 65535)
            val encoding = if (payload.filenameEncoding.equals("GBK", ignoreCase = true)) "GBK" else "UTF-8"
            val alertMode = when (payload.connectionAlertMode) {
                "notify", "approve" -> payload.connectionAlertMode
                else -> "off"
            }

            // Stage validated users before committing anything
            val existingByName = UserStore.users().associateBy { it.username }
            val restoredUsers = payload.users.mapNotNull { u ->
                val name = u.username.trim()
                if (name.isEmpty() || name.equals("anonymous", ignoreCase = true)) return@mapNotNull null
                val pwd = when {
                    !u.password.isNullOrEmpty() -> u.password
                    existingByName[name] != null -> existingByName[name]!!.password
                    else -> UserStore.generateStrongPassword(10)
                }
                FtpUser(
                    username = name,
                    password = pwd,
                    chroot = u.chroot,
                    permission = UserPermission.fromId(u.permission).id,
                    enabled = u.enabled,
                )
            }

            FsSettings.preferences().edit()
                .putString("portNum", port.toString())
                .putString("portRangePasvLow", pasvLow.toString())
                .putString("portRangePasvHigh", pasvHigh.toString())
                .putString("portNumImplicit", impPort.toString())
                .putString("external_pasv_host", payload.externalPasvHost.trim())
                .putString("filename_encoding", encoding)
                .putString(KeepAwake.KEY, KeepAwake.fromValue(payload.keepAwake).value)
                .putString(ThemeSetting.KEY, payload.theme)
                .putBoolean("allow_anonymous", payload.allowAnonymous)
                .putString("anon_max", payload.anonMaxCon.coerceIn(1, 9999).toString())
                .putBoolean("enable_logging", payload.enableLogging)
                .putBoolean("enable_trash_protection", payload.enableTrashProtection)
                .putBoolean("auto_media_scan", payload.autoMediaScan)
                .putString("transfer_speed_limit_kbps", payload.transferSpeedLimitKbps.coerceIn(0, 1_000_000).toString())
                .putBoolean("hide_dot_files", payload.hideDotFiles)
                .putBoolean("hide_android_dir", payload.hideAndroidDir)
                .putString("excluded_path_patterns", payload.excludedPatterns)
                .putString("idle_auto_stop_minutes", payload.idleAutoStopMinutes.coerceIn(0, 1440).toString())
                .putBoolean("auto_stop_on_network_change", payload.autoStopOnNetworkChange)
                .putBoolean("start_on_boot", payload.startOnBoot)
                .putString("connection_alert_mode", alertMode)
                .putBoolean("enable_web_companion", payload.enableWebCompanion)
                .putString("web_companion_port", webPort.toString())
                .putBoolean("denyUntilAllowed", payload.denyUntilAllowed)
                .putBoolean("denyOnFailedLogins", payload.denyOnFailedLogins && !payload.denyUntilAllowed)
                .putBoolean("disableBanner", payload.disableBanner)
                .putBoolean("disableFeat", payload.disableFeat)
                .putBoolean("disableSyst", payload.disableSyst)
                .apply()

            if (restoredUsers.isNotEmpty()) {
                UserStore.replaceAll(restoredUsers)
            }
            ThemeSetting.apply(context, payload.theme)
            FsService.checkUsersAvailable()
            FsService.restart()
            Result(ok = true, userCount = restoredUsers.size, passwordsRestored = payload.passwordsIncluded)
        } catch (e: Exception) {
            Result(ok = false, error = e.message)
        }
    }
}

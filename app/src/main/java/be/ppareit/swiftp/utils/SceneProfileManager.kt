// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.content.Context
import be.ppareit.swiftp.FsService
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.R
import be.ppareit.swiftp.server.UserPermission
import be.ppareit.swiftp.users.UserStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.UUID

/**
 * Built-in & custom scenario presets (e.g. Home Full Access, Office Read-Only, Upload Drop-Box)
 * for one-tap switching of permissions, filters, web companion, and auto-stop behavior.
 */
data class SceneProfile(
    val id: String = "",
    val name: String = "",
    val builtIn: Boolean = false,
    val userPermission: String = UserPermission.READ_WRITE.id,
    val allowAnonymous: Boolean = false,
    val trashProtection: Boolean = true,
    val hideDotFiles: Boolean = false,
    val hideAndroidDir: Boolean = false,
    val webCompanion: Boolean = false,
    val speedLimitKbps: Int = 0,
    val idleAutoStopMinutes: Int = 0,
    val autoStopOnNetworkChange: Boolean = false,
)

object SceneProfileManager {

    private const val PREF_CUSTOM_PROFILES = "custom_scene_profiles_json"
    private val gson = Gson()

    @JvmStatic
    fun allProfiles(context: Context): List<SceneProfile> {
        val localized = AppLanguageHelper.wrap(context)
        val builtIns = listOf(
            SceneProfile(
                id = "builtin_home",
                name = localized.getString(R.string.profile_home_name),
                builtIn = true,
                userPermission = UserPermission.READ_WRITE.id,
                allowAnonymous = false,
                trashProtection = true,
                hideDotFiles = false,
                hideAndroidDir = false,
                webCompanion = true,
                speedLimitKbps = 0,
                idleAutoStopMinutes = 0,
                autoStopOnNetworkChange = false,
            ),
            SceneProfile(
                id = "builtin_office",
                name = localized.getString(R.string.profile_office_name),
                builtIn = true,
                userPermission = UserPermission.READ_ONLY.id,
                allowAnonymous = false,
                trashProtection = true,
                hideDotFiles = true,
                hideAndroidDir = true,
                webCompanion = false,
                speedLimitKbps = 5120,
                idleAutoStopMinutes = 30,
                autoStopOnNetworkChange = true,
            ),
            SceneProfile(
                id = "builtin_dropbox",
                name = localized.getString(R.string.profile_dropbox_name),
                builtIn = true,
                userPermission = UserPermission.UPLOAD_ONLY.id,
                allowAnonymous = false,
                trashProtection = true,
                hideDotFiles = true,
                hideAndroidDir = true,
                webCompanion = true,
                speedLimitKbps = 0,
                idleAutoStopMinutes = 30,
                autoStopOnNetworkChange = true,
            ),
        )
        return builtIns + loadCustom()
    }

    @JvmStatic
    fun applyProfile(profile: SceneProfile) {
        val perm = UserPermission.fromId(profile.userPermission)
        val updatedUsers = UserStore.users().map { u ->
            u.copy(permission = perm.id)
        }
        UserStore.replaceAll(updatedUsers)

        FsSettings.preferences().edit()
            .putBoolean("allow_anonymous", profile.allowAnonymous)
            .putBoolean("enable_trash_protection", profile.trashProtection)
            .putBoolean("hide_dot_files", profile.hideDotFiles)
            .putBoolean("hide_android_dir", profile.hideAndroidDir)
            .putBoolean("enable_web_companion", profile.webCompanion)
            .putString("transfer_speed_limit_kbps", profile.speedLimitKbps.toString())
            .putString("idle_auto_stop_minutes", profile.idleAutoStopMinutes.toString())
            .putBoolean("auto_stop_on_network_change", profile.autoStopOnNetworkChange)
            .putString("active_scene_profile", profile.name)
            .apply()

        FsService.checkUsersAvailable()
        FsService.restart()
    }

    @JvmStatic
    fun saveCurrentAsProfile(name: String): SceneProfile {
        val primaryPerm = UserStore.users().firstOrNull { it.enabled }?.permission
            ?: UserPermission.READ_WRITE.id
        val profile = SceneProfile(
            id = "custom_${UUID.randomUUID().toString().substring(0, 8)}",
            name = name.trim(),
            builtIn = false,
            userPermission = primaryPerm,
            allowAnonymous = FsSettings.allowAnonymous(),
            trashProtection = FsSettings.isTrashProtectionEnabled(),
            hideDotFiles = FsSettings.isHideDotFilesEnabled(),
            hideAndroidDir = FsSettings.isHideAndroidDirEnabled(),
            webCompanion = FsSettings.isWebCompanionEnabled(),
            speedLimitKbps = FsSettings.getTransferSpeedLimitKbps(),
            idleAutoStopMinutes = FsSettings.getIdleAutoStopMinutes(),
            autoStopOnNetworkChange = FsSettings.isAutoStopOnNetworkChangeEnabled(),
        )
        val custom = loadCustom().toMutableList()
        custom.add(profile)
        saveCustom(custom)
        FsSettings.setActiveProfileName(profile.name)
        return profile
    }

    @JvmStatic
    fun deleteCustomProfile(id: String) {
        saveCustom(loadCustom().filterNot { it.id == id })
    }

    private fun loadCustom(): List<SceneProfile> {
        val json = FsSettings.preferences().getString(PREF_CUSTOM_PROFILES, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<SceneProfile>>() {}.type
            gson.fromJson<List<SceneProfile>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveCustom(list: List<SceneProfile>) {
        FsSettings.preferences().edit()
            .putString(PREF_CUSTOM_PROFILES, gson.toJson(list))
            .apply()
    }
}

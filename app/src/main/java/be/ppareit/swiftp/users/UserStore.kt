// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.users

import be.ppareit.swiftp.App
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.R
import be.ppareit.swiftp.Util
import be.ppareit.swiftp.server.AuthResult
import be.ppareit.swiftp.server.Authenticator
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.security.SecureRandom

/**
 * The users the app stores, and the answer the server asks of them.
 */
object UserStore : Authenticator {

    private const val USERS = "users"
    const val ALL_ALLOWED_FOLDERS = ""
    private val sp get() = FsSettings.preferences()
    private const val CHROOTS_NORMALIZED = "chrootsNormalized"
    private val random = SecureRandom()
    private val STRONG_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789@#_-"

    fun users(): List<FtpUser> {
        val stored = stored()
        if (sp.getBoolean(CHROOTS_NORMALIZED, false)) return stored
        val users = stored.map(::normalized)
        if (users != stored) save(users)
        sp.edit().putBoolean(CHROOTS_NORMALIZED, true).apply()
        return users
    }

    fun user(username: String?): FtpUser? = users().firstOrNull { it.username == username }

    fun add(user: FtpUser) {
        require(user(user.username) == null) { "User already exists" }
        save(stored() + user)
    }

    fun remove(username: String) {
        save(stored().filterNot { it.username == username })
    }

    fun modify(username: String, user: FtpUser): FtpUser {
        val current = stored()
        val idx = current.indexOfFirst { it.username == username }
        val updated = if (idx >= 0) {
            current.toMutableList().apply { set(idx, user) }
        } else {
            current + user
        }
        save(updated)
        return user(user.username) ?: user
    }

    fun replaceAll(users: List<FtpUser>) {
        save(users)
    }

    @JvmStatic
    fun hasAnyActiveLogin(): Boolean =
        users().any { it.enabled }
                || TempGuestStore.activeGuests().isNotEmpty()
                || FsSettings.allowAnonymous()

    @JvmStatic
    fun generateStrongPassword(length: Int = 12): String = buildString(length) {
        repeat(length) {
            append(STRONG_CHARS[random.nextInt(STRONG_CHARS.length)])
        }
    }

    fun isStranded(user: FtpUser): Boolean =
        user.enabled && user.chroot != ALL_ALLOWED_FOLDERS && !Util.isPathServed(user.chroot)

    fun strandedUsers(): List<FtpUser> = users().filter(::isStranded)

    fun serveAllAllowedFolders(username: String) {
        val user = user(username) ?: return
        modify(username, user.copy(chroot = ALL_ALLOWED_FOLDERS))
    }

    override fun authenticate(username: String, password: String): AuthResult {
        TempGuestStore.authenticate(username, password)?.let { return it }

        val user = user(username) ?: return AuthResult.Refused
        if (!user.enabled) return AuthResult.Refused
        if (user.password != password) return AuthResult.Refused
        if (user.chroot == ALL_ALLOWED_FOLDERS) {
            return AuthResult.Accepted(
                FsSettings.getDefaultChrootDir().path,
                user.accessPermission(),
            )
        }
        if (!Util.isPathServed(user.chroot)) return AuthResult.FolderNotShared
        return AuthResult.Accepted(user.chroot, user.accessPermission())
    }

    private fun stored(): List<FtpUser> {
        val context = App.getAppContext()
        if (sp.contains(USERS)) {
            val listType = object : TypeToken<List<FtpUser>>() {}.type
            val parsed: List<FtpUser>? = try {
                Gson().fromJson(sp.getString(USERS, null), listType)
            } catch (_: Exception) {
                null
            }
            if (parsed != null) return parsed
        }
        if (sp.contains("username")) {
            return listOf(
                FtpUser(
                    sp.getString("username", null) ?: context.getString(R.string.username_default),
                    sp.getString("password", null) ?: context.getString(R.string.password_default),
                    sp.getString("chrootDir", null) ?: ALL_ALLOWED_FOLDERS,
                )
            )
        }
        return listOf(
            FtpUser(
                context.getString(R.string.username_default),
                context.getString(R.string.password_default),
                ALL_ALLOWED_FOLDERS,
            )
        )
    }

    private fun save(users: List<FtpUser>) {
        sp.edit().putString(USERS, Gson().toJson(users)).apply()
    }

    private fun normalized(user: FtpUser): FtpUser =
        if (user.chroot != ALL_ALLOWED_FOLDERS
            && user.chroot == FsSettings.getLegacyDefaultChrootDir().path
        ) user.copy(chroot = ALL_ALLOWED_FOLDERS)
        else user
}

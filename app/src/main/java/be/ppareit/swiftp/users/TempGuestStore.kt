// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.users

import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.Util
import be.ppareit.swiftp.server.AuthResult
import be.ppareit.swiftp.server.UserPermission
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.security.SecureRandom
import java.util.UUID

/**
 * Time-limited / one-shot temporary guest credentials scoped to a chosen folder and permission.
 */
data class TempGuest(
    val id: String = "",
    val username: String = "",
    val password: String = "",
    val chroot: String = "",
    val permission: String = UserPermission.READ_ONLY.id,
    val expiresAtMs: Long = 0L,
    val expireOnStop: Boolean = false,
    val maxTransfers: Int = 0,
    val transfersUsed: Int = 0,
    val createdAtMs: Long = 0L,
) {
    fun accessPermission(): UserPermission = UserPermission.fromId(permission)

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (expiresAtMs > 0L && nowMs >= expiresAtMs) return true
        if (maxTransfers > 0 && transfersUsed >= maxTransfers) return true
        return false
    }
}

object TempGuestStore {

    private const val PREF_KEY = "temp_guests_json"
    private val gson = Gson()
    private val random = SecureRandom()
    private val PASS_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    private val sp get() = FsSettings.preferences()

    @JvmStatic
    @Synchronized
    fun activeGuests(): List<TempGuest> {
        val now = System.currentTimeMillis()
        val stored = loadRaw()
        val valid = stored.filterNot { it.isExpired(now) }
        if (valid.size != stored.size) {
            saveRaw(valid)
        }
        return valid
    }

    @JvmStatic
    @Synchronized
    fun createGuest(
        chroot: String,
        permission: UserPermission,
        durationMinutes: Int,
        expireOnStop: Boolean,
        maxTransfers: Int,
    ): TempGuest {
        val now = System.currentTimeMillis()
        val active = activeGuests()
        val usedNames = active.map { it.username }.toSet()
        var username: String
        do {
            val code = 1000 + random.nextInt(9000)
            username = "guest$code"
        } while (username in usedNames)

        val password = randomCode(8)
        val expiresAt = if (durationMinutes > 0) now + durationMinutes * 60_000L else 0L
        val guest = TempGuest(
            id = UUID.randomUUID().toString(),
            username = username,
            password = password,
            chroot = chroot,
            permission = permission.id,
            expiresAtMs = expiresAt,
            expireOnStop = expireOnStop,
            maxTransfers = maxTransfers.coerceAtLeast(0),
            transfersUsed = 0,
            createdAtMs = now,
        )
        saveRaw(active + guest)
        return guest
    }

    @JvmStatic
    @Synchronized
    fun revoke(id: String) {
        saveRaw(loadRaw().filterNot { it.id == id })
    }

    @JvmStatic
    @Synchronized
    fun clearAll() {
        saveRaw(emptyList())
    }

    @JvmStatic
    @Synchronized
    fun onServerStopped() {
        val remaining = activeGuests().filterNot { it.expireOnStop }
        saveRaw(remaining)
    }

    @JvmStatic
    @Synchronized
    fun recordTransfer(guestId: String?) {
        if (guestId.isNullOrEmpty()) return
        val now = System.currentTimeMillis()
        val updated = loadRaw().mapNotNull { g ->
            if (g.id != guestId) {
                if (g.isExpired(now)) null else g
            } else {
                val next = g.copy(transfersUsed = g.transfersUsed + 1)
                if (next.isExpired(now)) null else next
            }
        }
        saveRaw(updated)
    }

    @JvmStatic
    @Synchronized
    fun authenticate(username: String, password: String): AuthResult? {
        val guest = activeGuests().firstOrNull { it.username == username } ?: return null
        if (guest.password != password) return AuthResult.Refused
        val chroot = guest.chroot
        if (chroot == UserStore.ALL_ALLOWED_FOLDERS || chroot.isEmpty()) {
            return AuthResult.Accepted(
                FsSettings.getDefaultChrootDir().path,
                guest.accessPermission(),
                guest.id,
            )
        }
        if (!Util.isPathServed(chroot)) return AuthResult.FolderNotShared
        return AuthResult.Accepted(chroot, guest.accessPermission(), guest.id)
    }

    private fun randomCode(length: Int): String = buildString(length) {
        repeat(length) {
            append(PASS_CHARS[random.nextInt(PASS_CHARS.length)])
        }
    }

    private fun loadRaw(): List<TempGuest> {
        val json = sp.getString(PREF_KEY, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<TempGuest>>() {}.type
            gson.fromJson<List<TempGuest>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRaw(list: List<TempGuest>) {
        sp.edit().putString(PREF_KEY, gson.toJson(list)).apply()
    }
}

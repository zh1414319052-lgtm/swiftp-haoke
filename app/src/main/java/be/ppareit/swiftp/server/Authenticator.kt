// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.server

/** Access level granted to an authenticated FTP or companion Web session. */
enum class UserPermission(val id: String) {
    READ_WRITE("read_write"),
    READ_ONLY("read_only"),
    UPLOAD_ONLY("upload_only");

    fun canRead(): Boolean = this == READ_WRITE || this == READ_ONLY

    fun canWrite(): Boolean = this == READ_WRITE || this == UPLOAD_ONLY

    fun canDeleteOrRename(): Boolean = this == READ_WRITE

    companion object {
        @JvmStatic
        fun fromId(id: String?): UserPermission = when (id) {
            READ_ONLY.id -> READ_ONLY
            UPLOAD_ONLY.id -> UPLOAD_ONLY
            else -> READ_WRITE
        }
    }
}

/**
 * Where the host decides whether a login is accepted.
 *
 * Separate from [Settings], the server never learns how the host keeps its users.
 */
interface Authenticator {

    /** The chroot and permission the session starts with, or why it does not get one. */
    fun authenticate(username: String, password: String): AuthResult
}

/**
 * What the host answers when a session offers credentials.
 */
sealed interface AuthResult {

    /** The credentials are accepted and the session starts in [chroot]. */
    data class Accepted(
        val chroot: String,
        val permission: UserPermission = UserPermission.READ_WRITE,
        val guestId: String? = null,
    ) : AuthResult

    /** No such user, disabled account, or the wrong password. */
    object Refused : AuthResult

    /** The credentials are right, but the folder this user is restricted to is not served. */
    object FolderNotShared : AuthResult
}

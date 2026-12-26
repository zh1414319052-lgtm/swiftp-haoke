// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.users

import be.ppareit.swiftp.server.UserPermission
import com.google.gson.annotations.SerializedName

/**
 * One FTP user as the app stores and edits it.
 *
 * Every parameter has a default so that Kotlin emits a no-arg constructor for Gson,
 * keeping existing stored JSON fully backward compatible.
 */
data class FtpUser(
    @SerializedName(value = "username", alternate = ["mUsername"])
    val username: String = "",
    @SerializedName(value = "password", alternate = ["mPassword"])
    val password: String = "",
    @SerializedName(value = "chroot", alternate = ["mChroot"])
    val chroot: String = "",
    @SerializedName("permission")
    val permission: String = UserPermission.READ_WRITE.id,
    @SerializedName("enabled")
    val enabled: Boolean = true,
) {
    constructor(username: String, password: String, chroot: String) : this(
        username = username,
        password = password,
        chroot = chroot,
        permission = UserPermission.READ_WRITE.id,
        enabled = true,
    )

    fun accessPermission(): UserPermission = UserPermission.fromId(permission)
}

// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.gui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.MenuProvider
import be.ppareit.swiftp.BuildConfig
import be.ppareit.swiftp.R
import be.ppareit.swiftp.utils.Tv

/**
 * Shared Glacial Frosted MaterialToolbar across all secondary screens.
 * Explicitly tints navigation/overflow icons to glacial_ink_primary so dark & light modes stay crisp.
 */
object AppToolbar {

    @JvmStatic
    @JvmOverloads
    fun install(activity: AppCompatActivity, showUp: Boolean = true) {
        val toolbar = activity.findViewById<Toolbar>(R.id.my_toolbar) ?: return
        val ink = ContextCompat.getColor(activity, R.color.glacial_ink_primary)
        toolbar.setTitleTextColor(ink)
        toolbar.overflowIcon?.let {
            val wrapped = DrawableCompat.wrap(it.mutate())
            DrawableCompat.setTint(wrapped, ink)
            toolbar.overflowIcon = wrapped
        }
        activity.setSupportActionBar(toolbar)
        showUp(activity, showUp)
        if (!Tv.isTv(activity)) activity.addMenuProvider(AppMenu(activity), activity)
    }

    @JvmStatic
    fun showUp(activity: AppCompatActivity, show: Boolean) {
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(show && !Tv.isTv(activity))
        val toolbar = activity.findViewById<Toolbar>(R.id.my_toolbar) ?: return
        val ink = ContextCompat.getColor(activity, R.color.glacial_ink_primary)
        toolbar.navigationIcon?.let {
            val wrapped = DrawableCompat.wrap(it.mutate())
            DrawableCompat.setTint(wrapped, ink)
            toolbar.navigationIcon = wrapped
        }
    }

    private class AppMenu(private val activity: AppCompatActivity) : MenuProvider {

        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.menu, menu)
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            when (menuItem.itemId) {
                R.id.action_feedback -> sendFeedback()
                R.id.action_about -> activity.startActivity(Intent(activity, AboutActivity::class.java))
                else -> return false
            }
            return true
        }

        private fun sendFeedback() {
            val to = activity.getString(R.string.feedback_address)
            val subject = "FTP Server feedback"
            val message = "Device: " + Build.MODEL + "\n" +
                "Android version: " + Build.VERSION.RELEASE + "-" + Build.VERSION.SDK_INT + "\n" +
                "Application: " + BuildConfig.APPLICATION_ID + " (" + BuildConfig.FLAVOR + ")\n" +
                "Application version: " + BuildConfig.VERSION_NAME + " - " + BuildConfig.VERSION_CODE + "\n" +
                "Feedback: \n_"

            val emailIntent = Intent(Intent.ACTION_SEND)
            emailIntent.putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            emailIntent.putExtra(Intent.EXTRA_SUBJECT, subject)
            emailIntent.putExtra(Intent.EXTRA_TEXT, message)
            emailIntent.type = "message/rfc822"

            try {
                activity.startActivity(emailIntent)
                Toast.makeText(activity, R.string.use_english, Toast.LENGTH_LONG).show()
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(activity, R.string.unable_to_start_mail_client, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/*
Copyright 2011-2013 Pieter Pareit

This file is part of SwiFTP.

SwiFTP is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

SwiFTP is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with SwiFTP.  If not, see <http://www.gnu.org/licenses/>.
*/

package be.ppareit.swiftp.gui;

import static android.content.Context.NOTIFICATION_SERVICE;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import net.vrallev.android.cat.Cat;

import java.net.Inet6Address;
import java.net.InetAddress;

import be.ppareit.swiftp.FsService;
import be.ppareit.swiftp.FsSettings;
import be.ppareit.swiftp.R;
import be.ppareit.swiftp.utils.AppLanguageHelper;

public class FsNotification {

    public static final int NOTIFICATION_ID = 7890;

    private static final String CHANNEL_ID = "be.ppareit.swiftp.notification.channelId";

    /**
     * Will the user really see the notification?
     */
    public static boolean isVisible(Context context) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
        NotificationManager nm = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return false;
        NotificationChannel channel = nm.getNotificationChannel(CHANNEL_ID);
        // no channel yet means it was never created, so nothing blocked it either
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    /**
     * Formats an address into a clean FTP URL (including IPv6 brackets when applicable).
     */
    public static String formatFtpUrl(InetAddress address, int port) {
        String host = address.getHostAddress();
        if (host == null) return "-";
        if (address instanceof Inet6Address) {
            int zoneIndex = host.indexOf('%');
            if (zoneIndex > 0) host = host.substring(0, zoneIndex);
            host = "[" + host + "]";
        }
        return "ftp://" + host + ":" + port + "/";
    }

    /**
     * Returns the primary FTP URL (suitable for clipboard copy), or null when unavailable.
     */
    @Nullable
    public static String getPrimaryFtpUrl() {
        InetAddress address = FsService.getLocalInetAddress();
        if (address == null) return null;
        return formatFtpUrl(address, FsSettings.getPortNumber());
    }

    /**
     * Returns the companion HTTP Web UI URL if enabled & local IP is available, else null.
     */
    @Nullable
    public static String getWebCompanionUrl() {
        if (!FsSettings.isWebCompanionEnabled()) return null;
        InetAddress address = FsService.getLocalInetAddress();
        if (address == null) return null;
        return "http://" + address.getHostAddress() + ":" + FsSettings.getWebCompanionPort() + "/";
    }

    /**
     * The server address as shown to the user, "-" as long as there is no address.
     */
    public static String getServerAddressText() {
        String primaryUrl = getPrimaryFtpUrl();
        if (primaryUrl == null) return "-";
        if (FsSettings.isImplicitUsed()) {
            return primaryUrl + " (FTPS :" + FsSettings.getPortNumberImplicit() + ")";
        }
        return primaryUrl;
    }

    public static Notification setupNotification(Context context) {
        Cat.d("Setting up the notification");
        Context localized = AppLanguageHelper.wrap(context);
        // Get NotificationManager reference
        NotificationManager nm = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);

        String ipText = getServerAddressText();

        // Instantiate a Notification
        int icon = R.drawable.notification;
        CharSequence tickerText = String.format(
                localized.getString(R.string.notification_server_starting), ipText);
        long when = System.currentTimeMillis();

        // Define Notification's message and Intent
        CharSequence contentTitle = localized.getString(R.string.notification_title);
        CharSequence contentText = String.format(
                localized.getString(R.string.notification_text), ipText);

        Intent notificationIntent = new Intent(context, MainActivity.class);
        notificationIntent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(context, 0,
                notificationIntent, PendingIntent.FLAG_IMMUTABLE);

        int copyIcon = R.drawable.ic_copy;
        CharSequence copyText = localized.getString(R.string.notification_copy_text);
        Intent copyIntent = new Intent(context, FsService.class);
        copyIntent.setAction(FsService.ACTION_COPY_ADDRESS);
        PendingIntent copyPendingIntent = PendingIntent.getService(context, 1,
                copyIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        int stopIcon = R.drawable.ic_close;
        CharSequence stopText = localized.getString(R.string.notification_stop_text);
        Intent stopIntent = new Intent(context, FsService.class);
        stopIntent.setAction(FsService.ACTION_REQUEST_STOP);
        PendingIntent stopPendingIntent = PendingIntent.getService(context, 2,
                stopIntent, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);

        int preferenceIcon = R.drawable.ic_settings;
        CharSequence preferenceText = localized.getString(R.string.notif_settings_text);
        Intent preferenceIntent = new Intent(context, MainActivity.class);
        preferenceIntent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent preferencePendingIntent = PendingIntent.getActivity(context, 3,
                preferenceIntent, PendingIntent.FLAG_IMMUTABLE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            CharSequence name = localized.getString(R.string.notification_channel_name);
            String description = localized.getString(R.string.notification_channel_description);
            int importance = NotificationManager.IMPORTANCE_DEFAULT;
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, name, importance);
            channel.setDescription(description);
            nm.createNotificationChannel(channel);
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setContentIntent(contentIntent)
                .setSmallIcon(icon)
                .setTicker(tickerText)
                .setWhen(when)
                .setOngoing(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(Notification.PRIORITY_DEFAULT)  // Ignored on API >= 26
                .setShowWhen(false);

        if (getPrimaryFtpUrl() != null) {
            builder.addAction(copyIcon, copyText, copyPendingIntent);
        }
        builder.addAction(stopIcon, stopText, stopPendingIntent)
                .addAction(preferenceIcon, preferenceText, preferencePendingIntent);

        return builder.build();
    }

}

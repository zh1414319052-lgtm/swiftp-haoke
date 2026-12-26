/*
Copyright 2011-2013 Pieter Pareit
Copyright 2009 David Revell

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

package be.ppareit.swiftp;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.os.Environment;
import android.preference.PreferenceManager;
import android.util.ArraySet;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import be.ppareit.swiftp.utils.AllowedFolders;
import be.ppareit.swiftp.utils.AllFilesVolumes;
import be.ppareit.swiftp.utils.FileUtil;

public class FsSettings {

    private final static String TAG = FsSettings.class.getSimpleName();
    private static final SharedPreferences sp = getSharedPreferences();

    public static SharedPreferences preferences() {
        return sp;
    }

    public static boolean allowAnonymous() {
        return sp.getBoolean("allow_anonymous", false);
    }

    public static void setAllowAnonymous(boolean allow) {
        sp.edit().putBoolean("allow_anonymous", allow).apply();
    }

    /**
     * The anonymous login has its own chroot, it is not one of the users.
     *
     * Empty means the allowed folders, whichever they are, the same as
     * {@link be.ppareit.swiftp.users.UserStore#ALL_ALLOWED_FOLDERS}.
     *
     * Never chosen is empty too. It used to default to the literal "/storage/emulated/0".
     */
    public static String getAnonChroot() {
        final String chroot = sp.getString("anonChroot", "");
        // Only on the first read, like the users, or a folder chosen later is widened
        if (sp.getBoolean("anonChrootNormalized", false)) return chroot;
        sp.edit().putBoolean("anonChrootNormalized", true).apply();
        if (!chroot.isEmpty() && chroot.equals(getLegacyDefaultChrootDir().getPath())) {
            // Migrate this also to 'All allowed folders'
            setAnonChroot("");
            return "";
        }
        return chroot;
    }

    public static void setAnonChroot(String chroot) {
        sp.edit().putString("anonChroot", chroot).apply();
    }

    public static File getDefaultChrootDir() {
        if (!Util.useScopedStorage() && AllFilesVolumes.hasMultiple()) {
            return new File(AllFilesVolumes.VIRTUAL_ROOT);
        }
        return getLegacyDefaultChrootDir();
    }

    /**
     * The default chroot from before the volumes could be served by name under /storage, and
     * still the default with one volume. Older versions stored this very path for users that
     * never chose a folder, so the migrations recognize a frozen default by it.
     */
    public static File getLegacyDefaultChrootDir() {
        if (Util.useScopedStorage()) {
            final String chroot = AllowedFolders.defaultChroot();
            if (chroot != null && !chroot.isEmpty()) return new File(chroot);
            // Nothing granted yet. Fall through, so the UI still shows a sensible path.
        }

        File chrootDir;
        if (Environment.getExternalStorageState().equals(Environment.MEDIA_MOUNTED)) {
            chrootDir = Environment.getExternalStorageDirectory();
        } else {
            chrootDir = new File("/");
        }
        if (!chrootDir.isDirectory()) {
            Log.e(TAG, "getChrootDir: not a directory");
            // if this happens, we are screwed
            // we give it the application directory
            // but this will probably not be what the user wants
            return App.getAppContext().getFilesDir();
        }
        return chrootDir;
    }

    public static int getPortNumber() {
        return parseBoundedInt(sp.getString("portNum", "2121"), 2121, 1, 65535);
    }

    public static int getPortNumberImplicit() {
        int fallback = parseBoundedInt(
                App.getAppContext().getString(R.string.portnumber_default_implicit),
                2122, 1, 65535);
        return parseBoundedInt(sp.getString("portNumImplicit", String.valueOf(fallback)),
                fallback, 1, 65535);
    }

    public static int getAnonMaxConNumber() {
        return parseBoundedInt(sp.getString("anon_max", "1"), 1, 1, 9999);
    }

    private static int parseBoundedInt(String value, int fallback, int min, int max) {
        if (value == null) return fallback;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return fallback;
        try {
            int parsed = Integer.parseInt(trimmed);
            if (parsed < min || parsed > max) return fallback;
            return parsed;
        } catch (NumberFormatException e) {
            Log.w(TAG, "Invalid numeric preference value: " + value + ", falling back to " + fallback);
            return fallback;
        }
    }

    public static void setAnonMaxConNumber(int max) {
        sp.edit().putString("anon_max", String.valueOf(max)).apply();
    }

    /**
     * @return the SharedPreferences for this application
     */
    private static SharedPreferences getSharedPreferences() {
        final Context context = App.getAppContext();
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static String getExternalStorageUri() {
        return sp.getString("externalStorageUri", null);
    }

    public static void setExternalStorageUri(String externalStorageUri) {
        sp.edit().putString("externalStorageUri", externalStorageUri).apply();
    }

    /*
     * Returns whether the FTPS implicit port is enabled or not.
     * */
    public static boolean isImplicitUsed() {
        return sp.getBoolean("enableImplicitPort", false);
    }

    /*
     * Returns whether the plain port is disabled for FTPS implicit only use.
     * */
    public static boolean isImplicitOnly() {
        return sp.getBoolean("disablePlainPort", false);
    }

    /*
     * Returns the FTPS implicit port.
     * */
    public static int getImplicitPort() {
        return getPortNumberImplicit();
    }

    /*
     * Returns the FTPS implicit port.
     * */
    public static String getImplicitPortString() {
        String implicitPortDefault = App.getAppContext().getString(R.string.portnumber_default_implicit);
        return sp.getString("portNumImplicit", implicitPortDefault);
    }

    /*
     * Returns whether the FTPS implicit port is enabled or not.
     * */
    public static boolean isFeatDisabled() {
        return sp.getBoolean("disableFeat", false);
    }

    /*
     * Returns whether to require a client certificate.
     * */
    public static boolean useClientCert() {
        return sp.getBoolean("useClientCert", false);
    }

    /*
     * Returns the data connection range low port;
     * */
    public static int getPortRangeLow() {
        return parseRangePort(getPortRangeLowString());
    }

    /*
     * Returns the data connection range low port as a String;
     * */
    public static String getPortRangeLowString() {
        final String def = App.getAppContext().getString(R.string.portnumber_default_pasv_low);
        return sp.getString("portRangePasvLow", def);
    }

    /*
     * Returns the data connection range high port;
     * */
    public static int getPortRangeHigh() {
        return parseRangePort(getPortRangeHighString());
    }

    private static int parseRangePort(String value) {
        // null when preference screen is empty
        if (value == null) return 0;
        try {
            int port = Integer.parseInt(value.trim());
            if (port <= 0 || port > 65535) return 0;
            return port;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /*
     * Returns the data connection range high port as a String;
     * */
    public static String getPortRangeHighString() {
        final String def = App.getAppContext().getString(R.string.portnumber_default_pasv_high);
        return sp.getString("portRangePasvHigh", def);
    }

    /*
     * Returns whether FTPS SSL is enabled or not.
     * */
    public static boolean useSSL() {
        return sp.getBoolean("enableSsl", false);
    }

    /*
     * Returns whether SYST is disabled.
     * */
    public static boolean isSystDisabled() {
        return sp.getBoolean("disableSyst", false);
    }

    /*
     * Returns whether the banner text is disabled.
     * */
    public static boolean isBannerDisabled() {
        return sp.getBoolean("disableBanner", false);
    }

    /*
     * Returns whether user enabled encryption only (FTPS implicit and explicit only).
     * */
    public static boolean isEncryptionOnlyEnabled() {
        return sp.getBoolean("disablePlainNotExplicit", false);
    }

    /*
    * Returns the list of all IPs that have connected.
    * */
    public static Set<String> getIPList() {
        return sp.getStringSet("IPList", new ArraySet<>());
    }

    /*
    * Returns the list of IPs that have been allowed.
    * */
    public static Set<String> getAllowList() {
        return sp.getStringSet("AllowIPs", new ArraySet<>());
    }

    /*
    * Returns the list of IPs that are denied by failure.
    * */
    public static Set<String> getFailList() {
        return sp.getStringSet("FailIPs", new ArraySet<>());
    }

    /*
    * Puts reworked set of IPs to the all connected IPs list.
    * */
    public static void putIPList(Set<String> newList) {
        sp.edit().putStringSet("IPList", newList).apply();
    }

    /*
    * Puts reworked set of IPs to the denied by failure list.
    * */
    public static void putFailList(Set<String> newList) {
        sp.edit().putStringSet("FailIPs", newList).apply();
    }

    /*
    * Returns whether IP list deny until allowed is enabled.
    * */
    public static boolean isDenyUntilAllowed() {
        return sp.getBoolean("denyUntilAllowed", false);
    }

    /*
    * Returns whether IP list deny on failure is enabled.
    * */
    public static boolean isDenyOnFailedLogins() {
        return sp.getBoolean("denyOnFailedLogins", false);
    }

    /*
     * Returns the FTPS protocols selected by the user.
     * */
    public static Set<String> getAllowedProtocols() {
        return sp.getStringSet("FTPSProtocolList", new ArraySet<>());
    }

    public static boolean isLoggingEnabled() {
        final SharedPreferences sp = getSharedPreferences();
        return sp.getBoolean("enable_logging", false);
    }

    public static boolean isTrashProtectionEnabled() {
        return sp.getBoolean("enable_trash_protection", false);
    }

    public static void setTrashProtectionEnabled(boolean enabled) {
        sp.edit().putBoolean("enable_trash_protection", enabled).apply();
    }

    public static boolean isAutoMediaScanEnabled() {
        return sp.getBoolean("auto_media_scan", true);
    }

    public static int getTransferSpeedLimitKbps() {
        return parseBoundedInt(sp.getString("transfer_speed_limit_kbps", "0"), 0, 0, 1_000_000);
    }

    public static void setTransferSpeedLimitKbps(int kbps) {
        sp.edit().putString("transfer_speed_limit_kbps", String.valueOf(Math.max(0, kbps))).apply();
    }

    public static boolean isHideDotFilesEnabled() {
        return sp.getBoolean("hide_dot_files", false);
    }

    public static void setHideDotFilesEnabled(boolean enabled) {
        sp.edit().putBoolean("hide_dot_files", enabled).apply();
    }

    public static boolean isHideAndroidDirEnabled() {
        return sp.getBoolean("hide_android_dir", false);
    }

    public static void setHideAndroidDirEnabled(boolean enabled) {
        sp.edit().putBoolean("hide_android_dir", enabled).apply();
    }

    public static String getExcludedPatternsRaw() {
        return sp.getString("excluded_path_patterns", "");
    }

    public static List<String> getExcludedPatterns() {
        String raw = getExcludedPatternsRaw();
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String part : raw.split("[,;\\n]")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    public static String getExternalPasvHost() {
        String raw = sp.getString("external_pasv_host", "");
        return raw == null ? "" : raw.trim();
    }

    public static String getDefaultEncoding() {
        String enc = sp.getString("filename_encoding", "UTF-8");
        if ("GBK".equalsIgnoreCase(enc)) return "GBK";
        return "UTF-8";
    }

    public static int getIdleAutoStopMinutes() {
        return parseBoundedInt(sp.getString("idle_auto_stop_minutes", "0"), 0, 0, 1440);
    }

    public static boolean isAutoStopOnNetworkChangeEnabled() {
        return sp.getBoolean("auto_stop_on_network_change", false);
    }

    public static boolean isStartOnBootEnabled() {
        return sp.getBoolean("start_on_boot", false);
    }

    public static String getConnectionAlertMode() {
        String mode = sp.getString("connection_alert_mode", "off");
        if ("notify".equals(mode) || "approve".equals(mode)) return mode;
        return "off";
    }

    public static boolean isWebCompanionEnabled() {
        return sp.getBoolean("enable_web_companion", false);
    }

    public static void setWebCompanionEnabled(boolean enabled) {
        sp.edit().putBoolean("enable_web_companion", enabled).apply();
    }

    public static int getWebCompanionPort() {
        return parseBoundedInt(sp.getString("web_companion_port", "8080"), 8080, 1024, 65535);
    }

    public static String getActiveProfileName() {
        String name = sp.getString("active_scene_profile", "");
        return name == null ? "" : name;
    }

    public static void setActiveProfileName(String name) {
        sp.edit().putString("active_scene_profile", name == null ? "" : name).apply();
    }

}

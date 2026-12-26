/*******************************************************************************
 * Copyright (c) 2012-2013 Pieter Pareit.
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * <p>
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * <p>
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * <p>
 * Contributors:
 * Pieter Pareit - initial API and implementation
 ******************************************************************************/

package be.ppareit.swiftp.gui;

import android.Manifest;
import android.app.Activity;
import androidx.appcompat.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.viewmodel.CreationExtras;
import androidx.preference.EditTextPreference;
import androidx.preference.MultiSelectListPreference;
import androidx.preference.Preference;
import androidx.preference.CheckBoxPreference;
import androidx.preference.ListPreference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceScreen;
import androidx.preference.TwoStatePreference;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import android.text.InputType;
import android.text.TextUtils;
import android.text.util.Linkify;
import android.util.ArraySet;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import net.vrallev.android.cat.Cat;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import be.ppareit.swiftp.App;
import be.ppareit.swiftp.FsService;
import be.ppareit.swiftp.FsSettings;
import be.ppareit.swiftp.KeepAwake;
import be.ppareit.swiftp.R;
import be.ppareit.swiftp.Util;
import be.ppareit.swiftp.server.ServerProblem;
import be.ppareit.swiftp.server.UserPermission;
import be.ppareit.swiftp.users.FtpUser;
import be.ppareit.swiftp.users.TempGuestStore;
import be.ppareit.swiftp.users.UserStore;
import be.ppareit.swiftp.utils.AllowedFolders;
import be.ppareit.swiftp.utils.ConfigBackupManager;
import be.ppareit.swiftp.utils.FTPSSockets;
import be.ppareit.swiftp.utils.LegacyStoragePermission;
import be.ppareit.swiftp.utils.LocalNetwork;
import be.ppareit.swiftp.utils.SelfSignedCertGenerator;
import be.ppareit.swiftp.utils.StorageAccessMode;
import be.ppareit.swiftp.utils.StorageAccessModeStore;
import be.ppareit.swiftp.utils.TrafficSnapshot;
import be.ppareit.swiftp.utils.TransferMonitor;
import be.ppareit.swiftp.utils.Tv;

import be.ppareit.swiftp.utils.Logging;

/**
 * This is the main activity for swiftp, it enables the user to start the server service
 * and allows the users to change the settings.
 */
public class PreferenceFragment extends PreferenceFragmentCompat {

    private static final int POST_NOTIFICATIONS_REQUEST_CODE = 15;
    private static final int PICK_CERT_FILE_JKS = 84;
    private static final int PICK_CERT_FILE_BKS = 85;

    private static final SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(App.getAppContext());

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    // For a FIX that has nothing to choose, Storage access is not needed to ask
    private final FullAccessRequest fullAccess =
            new FullAccessRequest(this, granted -> updateAllowedFoldersPref());

    private boolean pendingExportWithPasswords = false;

    private final ActivityResultLauncher<String> exportBackupLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), uri -> {
                if (uri == null || getContext() == null) return;
                final Context appCtx = getContext().getApplicationContext();
                final boolean withPasswords = pendingExportWithPasswords;
                new Thread(() -> {
                    ConfigBackupManager.Result res =
                            ConfigBackupManager.exportToUri(appCtx, uri, withPasswords);
                    mHandler.post(() -> {
                        if (!isAdded()) return;
                        if (res.getOk()) {
                            Toast.makeText(requireContext(),
                                    getString(R.string.backup_export_success, res.getUserCount()),
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(requireContext(),
                                    getString(R.string.backup_export_failed,
                                            res.getError() == null ? "" : res.getError()),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }, "SwiFTP-BackupExport").start();
            });

    private final ActivityResultLauncher<String[]> importBackupLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null || getContext() == null) return;
                final Context appCtx = getContext().getApplicationContext();
                new Thread(() -> {
                    ConfigBackupManager.Result res =
                            ConfigBackupManager.importFromUri(appCtx, uri);
                    mHandler.post(() -> {
                        if (!isAdded()) return;
                        if (res.getOk()) {
                            Toast.makeText(requireContext(),
                                    getString(R.string.backup_import_success, res.getUserCount()),
                                    Toast.LENGTH_LONG).show();
                            if (getActivity() != null) {
                                getActivity().recreate();
                            }
                        } else {
                            Toast.makeText(requireContext(),
                                    getString(R.string.backup_import_failed,
                                            res.getError() == null ? "" : res.getError()),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }, "SwiFTP-BackupImport").start();
            });

    /** How long the reason a start failed stays in the switch summary. */
    private static final long FAILURE_SHOWN_MS = 10_000;

    /** The last start failure to show in the switch summary, or 0 for none. */
    private int failureSummary = 0;

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.preferences, rootKey);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView rv = getListView();
        if (rv != null && rv.getItemAnimator() instanceof SimpleItemAnimator) {
            ((SimpleItemAnimator) rv.getItemAnimator()).setSupportsChangeAnimations(false);
        }
    }

    @NonNull
    @Override
    public CreationExtras getDefaultViewModelCreationExtras() {
        return super.getDefaultViewModelCreationExtras();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Helps the list to get updated without recreating the UI.
        PreferenceScreen prefScreenAdvanced = findPref("preference_screen_advanced");
        if (prefScreenAdvanced != null) {
            prefScreenAdvanced.setOnPreferenceClickListener(preference -> {
                updateIPListWithChangesFromOtherSettings();
                PreferenceFragment advanced = new PreferenceFragment();
                Bundle args = new Bundle();
                args.putString(ARG_PREFERENCE_ROOT, "preference_screen_advanced");
                advanced.setArguments(args);
                getActivity().getSupportFragmentManager().beginTransaction()
                        .replace(R.id.main_activity_fragment, advanced, "preference_screen_advanced")
                        .addToBackStack("default")
                        .commit();
                return true;
            });
        }

        ServerDashboardPreference dashboard = findPref("server_dashboard");
        if (dashboard != null) {
            dashboard.setCallbacks(new ServerDashboardPreference.Callbacks() {
                @Override
                public void onToggleServer(boolean start) {
                    if (start) {
                        FsService.start();
                    } else {
                        FsService.stop();
                    }
                }

                @Override
                public void onCopyFtpAddress() {
                    copyPrimaryServerAddress();
                }

                @Override
                public void onCopyWebAddress() {
                    copyWebCompanionAddress();
                }

                @Override
                public void onOpenActiveClients() {
                    if (getContext() != null) {
                        FeatureDialogs.showActiveClientsDialog(getContext());
                    }
                }

                @Override
                public void onOpenQr() {
                    if (getContext() != null) {
                        QrConnectDialog.show(getContext());
                    }
                }

                @Override
                public void onOpenTempGuest() {
                    if (getContext() != null) {
                        FeatureDialogs.showTempGuestDialog(getContext());
                    }
                }

                @Override
                public void onOpenHistory() {
                    if (getActivity() != null) {
                        startActivity(new Intent(getActivity(), TransferHistoryActivity.class));
                    }
                }

                @Override
                public void onOpenTrash() {
                    if (getActivity() != null) {
                        startActivity(new Intent(getActivity(), TrashActivity.class));
                    }
                }

                @Override
                public void onOpenClipboard() {
                    if (getContext() != null) {
                        FeatureDialogs.showLanClipboardDialog(getContext());
                    }
                }

                @Override
                public void onOpenProfiles() {
                    if (getContext() != null) {
                        FeatureDialogs.showSceneProfilesDialog(
                                getContext(), PreferenceFragment.this::refreshAllMainPrefs);
                    }
                }

                @Override
                public void onOpenHealth() {
                    if (getActivity() != null) {
                        startActivity(new Intent(getActivity(), HealthCheckActivity.class));
                    }
                }
            });
            updateRunningState();
        }

        TwoStatePreference webCompanionPref = findPref("enable_web_companion");
        if (webCompanionPref != null) {
            webCompanionPref.setOnPreferenceChangeListener((preference, newValue) -> {
                FsService.restart();
                return true;
            });
        }

        PreferenceScreen prefScreen = findPref("preference_screen");
        Preference marketVersionPref = findPref("market_version");
        if (prefScreen != null) {
            if (!App.isFreeVersion()) {
                prefScreen.removePreference(marketVersionPref);
            }
            if (!(App.isPackageInstalled("com.android.vending") ||
                    App.isPackageInstalled("com.google.market"))) {
                prefScreen.removePreference(marketVersionPref);
            }
        }
        if (marketVersionPref != null) {
            marketVersionPref.setOnPreferenceClickListener(preference -> {
                // start the market at our application
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.setData(Uri.parse("market://details?id=be.ppareit.swiftp"));
                try {
                    startActivity(intent);
                } catch (ActivityNotFoundException e) {
                    // The store can be installed and still take no market links, when disabled
                    intent.setData(Uri.parse(
                            "https://play.google.com/store/apps/details?id=be.ppareit.swiftp"));
                    try {
                        startActivity(intent);
                    } catch (ActivityNotFoundException ignored) {
                        Cat.e("No store and no browser to show the store version");
                    }
                }
                return false;
            });
        }

        Preference serverProblemPref = findPref("server_problem");
        if (serverProblemPref != null) {
            updateServerProblemPref();
            serverProblemPref.setOnPreferenceClickListener(preference -> {
                FsService.clearProblem();
                updateServerProblemPref();
                return true;
            });
        }

        Preference manageUsersPref = findPref("manage_users");
        if (manageUsersPref != null) {
            updateUsersPref();
            manageUsersPref.setOnPreferenceClickListener((preference) -> {
                startActivity(new Intent(getActivity(), ManageUsersActivity.class));
                return true;
            });
        }

        FixablePreference allowedFoldersPref = findPref("allowed_folders");
        if (allowedFoldersPref != null) {
            updateAllowedFoldersPref();
            allowedFoldersPref.setOnPreferenceClickListener((preference) -> {
                if (allowedFoldersPref.isShowingFix()
                        && FullAccessRequest.isOnlyChoice(requireContext())) {
                    fullAccess.launch();
                } else {
                    startActivity(new Intent(getActivity(), AllowedFoldersActivity.class));
                }
                return true;
            });
        }

        EditTextPreference portNumberPref = findPref("portNum");
        if (portNumberPref != null) {
            portNumberPref.setSummary(String.valueOf(FsSettings.getPortNumber()));
            portNumberPref.setOnPreferenceChangeListener((preference, newValue) -> {
                String newPortNumberString = newValue == null ? "" : ((String) newValue).trim();
                if (newPortNumberString.equals(preference.getSummary()))
                    return false;
                int portNumber = 0;
                try {
                    portNumber = Integer.parseInt(newPortNumberString);
                } catch (Exception e) {
                    Cat.d("Error parsing port number! Moving on...");
                }
                if (portNumber <= 0 || 65535 < portNumber) {
                    Toast.makeText(getActivity(),
                            R.string.port_validation_error,
                            Toast.LENGTH_LONG).show();
                    return false;
                }
                String normalized = String.valueOf(portNumber);
                preference.setSummary(normalized);
                FsService.restart();
                return true;
            });
        }

        final ListPreference keepAwakePref = findPref(KeepAwake.KEY);
        if (keepAwakePref != null) {
            keepAwakePref.setOnPreferenceChangeListener((preference, newValue) -> {
                KeepAwake chosen = KeepAwake.fromValue((String) newValue);
                if (KeepAwake.fromValue(keepAwakePref.getValue()) == KeepAwake.NEVER
                        && chosen != KeepAwake.NEVER) {
                    // Not yet: only once the user confirms, setValue does not come back here
                    KeepAwakeReport.confirmLeavingNever(requireContext(), chosen, () -> {
                        keepAwakePref.setValue(chosen.getValue());
                        FsService.restart();
                    });
                    return false;
                }
                FsService.restart();
                return true;
            });
        }

        final ListPreference themePref = findPref(ThemeSetting.KEY);
        if (themePref != null) {
            themePref.setOnPreferenceChangeListener((preference, newValue) -> {
                ThemeSetting.apply(requireContext(), (String) newValue);
                return true;
            });
        }

        Preference ftpsCategory = findPref("ftps");
        if (ftpsCategory != null) {
            // FTPS needs an imported certificate, and a TV has no document picker to import it
            ftpsCategory.setVisible(!Tv.isTv(requireContext()));
        }
        Preference implicitPortPref = findPref("portNumImplicit");
        if (implicitPortPref != null) {
            // The FTPS port sits with the other ports, it goes with FTPS
            implicitPortPref.setVisible(!Tv.isTv(requireContext()));
        }

        TwoStatePreference serverNotificationPref = findPref("show_server_notification");
        if (serverNotificationPref != null) {
            // no notification shade on TV, so don't show request
            serverNotificationPref.setVisible(!Tv.isTv(requireContext()));
            serverNotificationPref.setOnPreferenceChangeListener((preference, newValue) -> {
                onServerNotificationToggled();
                // Never flip on the tap alone, the system decides and onResume shows it
                return false;
            });
        }

        Preference helpPref = findPref("help");
        if (helpPref != null) {
            helpPref.setOnPreferenceClickListener(preference -> {
                Cat.v("On preference help clicked");
                Context context = getActivity();
                AlertDialog ad = new AlertDialog.Builder(context)
                        .setTitle(R.string.help_dlg_title)
                        .setMessage(R.string.help_dlg_message)
                        .setPositiveButton(android.R.string.ok, null)
                        .create();
                ad.show();
                Linkify.addLinks((TextView) ad.findViewById(android.R.id.message),
                        Linkify.ALL);
                return true;
            });
        }

        Preference aboutPref = findPref("about");
        if (aboutPref != null) {
            aboutPref.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(getActivity(), AboutActivity.class));
                return true;
            });
        }

        Preference logsPref = findPref("logs");
        if (logsPref != null) {
            logsPref.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(getActivity(), LogActivity.class));
                return true;
            });
        }

        Preference logCheckbox = findPref("enable_logging");
        if (logCheckbox != null) {
            logCheckbox.setOnPreferenceChangeListener((preference, newValue) -> {
                if (!(boolean) newValue) Logging.clearLogFile();
                return true;
            });
        }

        // Used to set the low side of the port range for data connections.
        // Set both low and high to empty or 0 to use random.
        EditTextPreference pasvRangeLow = findPref("portRangePasvLow");
        if (pasvRangeLow != null) {
            pasvRangeLow.setOnPreferenceChangeListener((preference, newValue) -> {
                String lowDefault = requireContext().getString(R.string.portnumber_default_pasv_low);
                String validated = validatePasvPortValue((String) newValue, lowDefault);
                if (validated == null) {
                    Toast.makeText(getActivity(),
                            R.string.port_range_validation_error,
                            Toast.LENGTH_LONG).show();
                    return false;
                }
                preference.setSummary(validated);
                FsService.restart();
                return true;
            });
            pasvRangeLow.setSummary(FsSettings.getPortRangeLowString());
        }

        // Used to set the high side of the port range for data connections.
        // Set both low and high to empty or 0 to use random.
        EditTextPreference pasvRangeHigh = findPref("portRangePasvHigh");
        if (pasvRangeHigh != null) {
            pasvRangeHigh.setOnPreferenceChangeListener((preference, newValue) -> {
                String highDefault = requireContext().getString(R.string.portnumber_default_pasv_high);
                String validated = validatePasvPortValue((String) newValue, highDefault);
                if (validated == null) {
                    Toast.makeText(getActivity(),
                            R.string.port_range_validation_error,
                            Toast.LENGTH_LONG).show();
                    return false;
                }
                preference.setSummary(validated);
                FsService.restart();
                return true;
            });
            pasvRangeHigh.setSummary(FsSettings.getPortRangeHighString());
        }

        // Allows user to choose the TLS implicit port
        EditTextPreference impicitPort = findPref("portNumImplicit");
        if (impicitPort != null) {
            String implicitPortDefault = requireContext().getString(R.string.portnumber_default_implicit);
            impicitPort.setOnPreferenceChangeListener((preference, newValue) -> {
                String raw = newValue == null ? "" : ((String) newValue).trim();
                String iport = raw.isEmpty() ? implicitPortDefault : raw;
                int portNumber = -1;
                try {
                    portNumber = Integer.parseInt(iport);
                } catch (NumberFormatException ignored) {
                }
                if (portNumber < 1 || portNumber > 65535) {
                    Toast.makeText(getActivity(),
                            R.string.port_implicit_validation_error,
                            Toast.LENGTH_LONG).show();
                    return false;
                }
                String normalized = String.valueOf(portNumber);
                preference.setSummary(normalized);
                CheckBoxPreference enableImplicit = findPref("enableImplicitPort");
                if (enableImplicit != null && enableImplicit.isChecked()) {
                    enableImplicit.setSummary(normalized);
                }
                FsService.restart();
                return true;
            });
            impicitPort.setSummary(String.valueOf(FsSettings.getPortNumberImplicit()));
        }

        // Enables use of the TLS implicit port so that users can keep this port disabled if not using it.
        CheckBoxPreference enableImplicit = findPref("enableImplicitPort");
        if (enableImplicit != null) {
            enableImplicit.setOnPreferenceChangeListener((preference, newValue) -> {
                if ((boolean) newValue) {
                    preference.setSummary(String.valueOf(FsSettings.getPortNumberImplicit()));
                } else {
                    preference.setSummary(R.string.enable_tls_implicit_off_summary);
                }
                FsService.restart();
                return true;
            });
            if (enableImplicit.isChecked()) {
                enableImplicit.setSummary(String.valueOf(FsSettings.getPortNumberImplicit()));
            } else {
                enableImplicit.setSummary(R.string.enable_tls_implicit_off_summary);
            }
        }

        // Allows the user to import the keystore certificate
        CheckBoxPreference certKeystore = findPref("certKeyStore");
        if (certKeystore != null) {
            certKeystore.setOnPreferenceChangeListener((preference, newValue) -> {
                if ((boolean) newValue) {
                    return startIntentForCertificateFile(PICK_CERT_FILE_JKS);
                } else {
                    FTPSSockets.deleteKeyStore();
                    certKeystore.setSummary(getString(R.string.found_x));
                    EditTextPreference certPass = findPref("certPassword");
                    if (certPass != null && certPass.getSummary() != null) {
                        String passSum = certPass.getSummary().toString();
                        if (passSum.contains(getString(R.string.found_check_green))) {
                            passSum = passSum.replace(getString(R.string.found_check_green),
                                    getString(R.string.found_check));
                        }
                        certPass.setSummary(passSum);
                    }
                    FsService.restart();
                }
                return true;
            });
            if (isCertFileFound("storej.jks")) {
                certKeystore.setSummary(getString(R.string.found_check));
            } else {
                certKeystore.setChecked(false);
                certKeystore.setSummary(getString(R.string.found_x));
            }
        }

        // Allows the user to import the trust store certificate
        CheckBoxPreference certTrustStore = findPref("certTrustStore");
        if (certTrustStore != null) {
            certTrustStore.setOnPreferenceChangeListener((preference, newValue) -> {
                if ((boolean) newValue) {
                    return startIntentForCertificateFile(PICK_CERT_FILE_BKS);
                } else {
                    FTPSSockets.deleteTrustStore();
                    certTrustStore.setSummary(getString(R.string.found_x));
                    FsService.restart();
                }
                return true;
            });
            if (isCertFileFound("storeb.bks")) {
                certTrustStore.setSummary(getString(R.string.found_check));
            } else {
                certTrustStore.setChecked(false);
                certTrustStore.setSummary(getString(R.string.found_x));
            }
        }

        // Allows user to input the certificate password
        boolean keyCertGood = FTPSSockets.checkKeyStore();
        boolean trustCertGood = FTPSSockets.checkTrustStore();
        String certCheckS = getString(R.string.found_check_green);
        EditTextPreference certPass = findPref("certPassword");
        if (certPass != null && certKeystore != null && certTrustStore != null) {
            certPass.setSummary(sp.getString("certPassStar", ""));
            certPass.setOnPreferenceChangeListener((preference, newValue) -> {
                String pass = (String) newValue;
                FTPSSockets.putCertPass(pass);

                boolean keyCertGood2 = FTPSSockets.checkKeyStore();
                boolean trustCertGood2 = FTPSSockets.checkTrustStore();
                if (keyCertGood2) certKeystore.setSummary(certCheckS);
                if (trustCertGood2) certTrustStore.setSummary(certCheckS);
                else certTrustStore.setSummary(getString(R.string.found_check));

                StringBuilder sHidden = new StringBuilder();
                for (int i = 0; i < pass.length(); i++) {
                    sHidden.append("*");
                }
                sp.edit().putString("certPassStar", sHidden.toString()).apply();
                certPass.setText(""); // Don't keep here. It goes to encrypted pref. Show can add back.
                if (keyCertGood2) {
                    certPass.setSummary(certCheckS + " " + sHidden);
                } else {
                    certPass.setSummary(getString(R.string.found_check) + " " + sHidden);
                    certKeystore.setSummary(getString(R.string.found_check));
                }
                FsService.restart();
                return true;
            });
            if (keyCertGood) {
                certKeystore.setSummary(certCheckS);
                String currentCertPassS = "";
                if (certPass.getSummary() != null)
                    currentCertPassS = certPass.getSummary().toString();
                certPass.setSummary(certCheckS + " " + currentCertPassS);
            } else {
                certPass.setSummary(getString(R.string.found_check) + " " + sp.getString("certPassStar", ""));
            }
            if (trustCertGood) {
                certTrustStore.setSummary(certCheckS);
            }
        }

        // Shows and hides the certificate password in the UI as well as scrubbing from plain text.
        CheckBoxPreference certShowPass = findPref("certShowPassword");
        if (certShowPass != null && certPass != null) {
            certShowPass.setOnPreferenceChangeListener((preference, newValue) -> {
                String checkMark;
                if (FTPSSockets.checkKeyStore()) checkMark = certCheckS;
                else if (FTPSSockets.getCertPass().length > 0)
                    checkMark = getString(R.string.found_check);
                else checkMark = getString(R.string.found_x);
                if ((boolean) newValue) {
                    certPass.setSummary(checkMark + " " + new String(FTPSSockets.getCertPass()));
                    certPass.setText(new String(FTPSSockets.getCertPass()));
                    certPass.setOnBindEditTextListener(editText -> editText.setInputType(
                            EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    );
                } else {
                    certPass.setSummary(checkMark + " " + sp.getString("certPassStar", ""));
                    certPass.setText("");
                    certPass.setOnBindEditTextListener(editText -> editText.setInputType(
                            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
                    );
                }
                return true;
            });
            certShowPass.setChecked(false); // Default is hidden so keep it correctly checked.
        }

        // Enables need of the client certificate.
        CheckBoxPreference useClientCert = findPref("useClientCert");
        if (useClientCert != null) {
            if (Build.VERSION.SDK_INT <= 23) {
                // Don't enable on Android 6 to avoid confusion there.
                useClientCert.setChecked(false);
                useClientCert.setEnabled(false);
            }
            useClientCert.setOnPreferenceChangeListener((preference, newValue) -> {
                FsService.restart();
                return true;
            });
        }

        // The allow/deny list where users can select to allow or deny IPs.
        MultiSelectListPreference ipList = findPref("ip_list");
        if (ipList != null) {
            Set<String> list = FsSettings.getIPList();
            Set<String> allowList = FsSettings.getAllowList();
            CharSequence[] cs = new CharSequence[0];
            cs = list.toArray(cs);
            Arrays.sort(cs);
            ipList.setEntries(cs);
            ipList.setEntryValues(cs);
            ipList.setDefaultValue(allowList);
            ipList.setOnPreferenceChangeListener((preference, newValue) -> {
                HashSet<CharSequence> csNew = (HashSet<CharSequence>) newValue;
                Set<String> failList = FsSettings.getFailList();
                Set<String> newList = new ArraySet<>();
                newList.addAll(failList);
                boolean failListSave = false;
                ArraySet<String> allows = new ArraySet<>();
                for (CharSequence newValueCS : csNew) {
                    String newValueS = newValueCS.toString();
                    allows.add(newValueS);
                    if (!failList.isEmpty() && failList.contains(newValueS)) {
                        // Its being allowed so remove from fail list
                        newList.remove(newValueS);
                        failListSave = true;
                    }
                }
                if (failListSave) FsSettings.putFailList(newList);
                putAllowList(allows);
                return true;
            });
        }

        // Allows user to manually add an IP or a small to large group of IPs using *.
        EditTextPreference manualAddIP = findPref("manuallyAddIP");
        if (manualAddIP != null) {
            manualAddIP.setOnPreferenceChangeListener((preference, newValue) -> {
                Set<String> list2 = FsSettings.getIPList();
                Set<String> newList = new ArraySet<>();
                String address = (String) newValue;
                if (address.isEmpty()) return true; // don't allow empty
                if (!list2.contains(address)) {
                    char c = address.charAt(0);
                    if (Character.isLetterOrDigit(c)) address = File.separator + address;
                    newList.add(address);
                    newList.addAll(list2);
                    FsSettings.putIPList(newList);
                    updateIPListWithChangesFromOtherSettings();
                }
                return true;
            });
        }

        // Clears all IPs from the allow/deny list that are not selected as allowed.
        CheckBoxPreference clearUnusedIPs = findPref("clearUnusedIPs");
        if (clearUnusedIPs != null) {
            clearUnusedIPs.setOnPreferenceChangeListener((preference, newValue) -> {
                if ((boolean) newValue) {
                    // Can simply replace with the allow list as that's all that will be left
                    Set<String> allowList1 = FsSettings.getAllowList();
                    FsSettings.putIPList(allowList1);
                    updateIPListWithChangesFromOtherSettings();
                }
                mHandler.postDelayed(() -> {
                    if (isAdded()) clearUnusedIPs.setChecked(false);
                }, 1000);
                return true;
            });
        }

        // Deny all IPs except for ones that are user selected as allowed.
        CheckBoxPreference denyUntil = findPref("denyUntilAllowed");
        if (denyUntil != null) {
            denyUntil.setOnPreferenceChangeListener((preference, newValue) -> {
                CheckBoxPreference denyOnFailed = findPref("denyOnFailedLogins");
                if (denyOnFailed != null) {
                    if ((boolean) newValue) {
                        denyOnFailed.setChecked(false);
                        denyOnFailed.setEnabled(false);
                    } else {
                        denyOnFailed.setChecked(false);
                        denyOnFailed.setEnabled(true);
                    }
                }
                return true;
            });
            if (denyUntil.isChecked()) {
                CheckBoxPreference denyOnFailed = findPref("denyOnFailedLogins");
                if (denyOnFailed != null) {
                    denyOnFailed.setChecked(false);
                    denyOnFailed.setEnabled(false);
                }
            }
        }

        // Deny IPs when they fail on username or password too many times.
        CheckBoxPreference denyOnFailed = findPref("denyOnFailedLogins");
        if (denyOnFailed != null && denyUntil != null) {
            denyOnFailed.setOnPreferenceChangeListener((preference, newValue) -> {
                if ((boolean) newValue) {
                    denyUntil.setChecked(false);
                    denyUntil.setEnabled(false);
                } else {
                    denyUntil.setChecked(false);
                    denyUntil.setEnabled(true);
                }
                return true;
            });
            if (denyOnFailed.isChecked()) {
                denyUntil.setChecked(false);
                denyUntil.setEnabled(false);
            }
        }

        // Used to require TLS implicit only
        CheckBoxPreference disablePlainPort = findPref("disablePlainPort");
        if (disablePlainPort != null) {
            disablePlainPort.setOnPreferenceChangeListener((preference, newValue) -> {
                CheckBoxPreference disablePlainNotExplicit = findPref("disablePlainNotExplicit");
                if (disablePlainNotExplicit != null) {
                    if ((boolean) newValue) {
                        disablePlainNotExplicit.setChecked(false);
                        disablePlainNotExplicit.setEnabled(false);
                    } else {
                        disablePlainNotExplicit.setChecked(false);
                        disablePlainNotExplicit.setEnabled(true);
                    }
                }
                FsService.restart();
                return true;
            });
            if (disablePlainPort.isChecked()) {
                CheckBoxPreference disablePlainNotExplicit = findPref("disablePlainNotExplicit");
                if (disablePlainNotExplicit != null) {
                    disablePlainNotExplicit.setChecked(false);
                    disablePlainNotExplicit.setEnabled(false);
                }
            }
        }

        // Used to disable plain connections but allow TLS explicit connections. Explicit starts off
        // as a plain connection.
        CheckBoxPreference disablePlainNotExplicit = findPref("disablePlainNotExplicit");
        if (disablePlainNotExplicit != null && disablePlainPort != null) {
            disablePlainNotExplicit.setOnPreferenceChangeListener((preference, newValue) -> {
                if ((boolean) newValue) {
                    disablePlainPort.setChecked(false);
                    disablePlainPort.setEnabled(false);
                } else {
                    disablePlainPort.setChecked(false);
                    disablePlainPort.setEnabled(true);
                }
                FsService.restart();
                return true;
            });
            if (disablePlainNotExplicit.isChecked()) {
                disablePlainPort.setChecked(false);
                disablePlainPort.setEnabled(false);
            }
        }

        MultiSelectListPreference limitTLSProtocols = findPref("limitTLSProtocols");
        if (limitTLSProtocols != null) {
            final CharSequence[] tlsProtocols = FTPSSockets.getSupportedProtocols();
            limitTLSProtocols.setEntries(tlsProtocols);
            limitTLSProtocols.setEntryValues(tlsProtocols);
            limitTLSProtocols.setOnPreferenceChangeListener((preference, newValue) -> {
                HashSet<CharSequence> csNew = (HashSet<CharSequence>) newValue;
                Set<String> newList = new ArraySet<>();
                for (CharSequence newValueCS : csNew) {
                    String newValueS = newValueCS.toString();
                    newList.add(newValueS);
                }
                putProtocolList(newList);
                FsService.restart();
                return true;
            });
        }

        EditTextPreference webPortPref = findPref("web_companion_port");
        if (webPortPref != null) {
            webPortPref.setSummary(String.valueOf(FsSettings.getWebCompanionPort()));
            webPortPref.setOnPreferenceChangeListener((preference, newValue) -> {
                String raw = newValue == null ? "" : ((String) newValue).trim();
                int port = -1;
                try {
                    port = Integer.parseInt(raw);
                } catch (NumberFormatException ignored) {
                }
                if (port < 1024 || port > 65535) {
                    Toast.makeText(getActivity(),
                            R.string.port_range_validation_error,
                            Toast.LENGTH_LONG).show();
                    return false;
                }
                preference.setSummary(String.valueOf(port));
                FsService.restart();
                return true;
            });
        }

        EditTextPreference externalPasvPref = findPref("external_pasv_host");
        if (externalPasvPref != null) {
            String curHost = FsSettings.getExternalPasvHost();
            externalPasvPref.setSummary(curHost.isEmpty()
                    ? getString(R.string.external_pasv_host_summary) : curHost);
            externalPasvPref.setOnPreferenceChangeListener((preference, newValue) -> {
                String host = newValue == null ? "" : ((String) newValue).trim();
                preference.setSummary(host.isEmpty()
                        ? getString(R.string.external_pasv_host_summary) : host);
                return true;
            });
        }

        EditTextPreference excludedPatternsPref = findPref("excluded_path_patterns");
        if (excludedPatternsPref != null) {
            String curPatterns = FsSettings.getExcludedPatternsRaw().trim();
            excludedPatternsPref.setSummary(curPatterns.isEmpty()
                    ? getString(R.string.excluded_patterns_summary) : curPatterns);
            excludedPatternsPref.setOnPreferenceChangeListener((preference, newValue) -> {
                String val = newValue == null ? "" : ((String) newValue).trim();
                preference.setSummary(val.isEmpty()
                        ? getString(R.string.excluded_patterns_summary) : val);
                return true;
            });
        }

        ListPreference encodingPref = findPref("filename_encoding");
        if (encodingPref != null) {
            encodingPref.setOnPreferenceChangeListener((preference, newValue) -> {
                FsService.restart();
                return true;
            });
        }

        ListPreference idleStopPref = findPref("idle_auto_stop_minutes");
        if (idleStopPref != null) {
            idleStopPref.setOnPreferenceChangeListener((preference, newValue) -> {
                FsService.restart();
                return true;
            });
        }

        CheckBoxPreference autoStopNetPref = findPref("auto_stop_on_network_change");
        if (autoStopNetPref != null) {
            autoStopNetPref.setOnPreferenceChangeListener((preference, newValue) -> {
                FsService.restart();
                return true;
            });
        }

        Preference genCertPref = findPref("generate_self_signed_cert");
        if (genCertPref != null) {
            genCertPref.setOnPreferenceClickListener(preference -> {
                preference.setEnabled(false);
                Toast.makeText(requireContext(), R.string.cert_generating_toast, Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    SelfSignedCertGenerator.GenerationResult res =
                            SelfSignedCertGenerator.generateAndInstall();
                    mHandler.post(() -> {
                        if (!isAdded()) return;
                        preference.setEnabled(true);
                        if (res.getSuccess()) {
                            String green = getString(R.string.found_check_green);
                            CheckBoxPreference ks = findPref("certKeyStore");
                            if (ks != null) {
                                ks.setChecked(true);
                                ks.setSummary(green);
                            }
                            CheckBoxPreference ts = findPref("certTrustStore");
                            if (ts != null) {
                                ts.setChecked(true);
                                ts.setSummary(green);
                            }
                            EditTextPreference cp = findPref("certPassword");
                            if (cp != null) {
                                cp.setSummary(green + " " + sp.getString("certPassStar", ""));
                            }
                            Toast.makeText(requireContext(),
                                    R.string.cert_generate_success,
                                    Toast.LENGTH_LONG).show();
                            FsService.restart();
                        } else {
                            Toast.makeText(requireContext(),
                                    getString(R.string.cert_generate_failed,
                                            res.getErrorMessage() == null ? "" : res.getErrorMessage()),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }, "SwiFTP-CertGen").start();
                return true;
            });
        }

        Preference exportConfigPref = findPref("backup_export_config");
        if (exportConfigPref != null) {
            exportConfigPref.setOnPreferenceClickListener(preference -> {
                new AlertDialog.Builder(requireContext())
                        .setTitle(R.string.backup_export_title)
                        .setMessage(R.string.backup_export_password_prompt)
                        .setPositiveButton(R.string.backup_export_without_passwords, (d, w) -> {
                            pendingExportWithPasswords = false;
                            exportBackupLauncher.launch("swiftp-config.json");
                        })
                        .setNeutralButton(R.string.backup_export_with_passwords, (d, w) -> {
                            pendingExportWithPasswords = true;
                            exportBackupLauncher.launch("swiftp-config.json");
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .show();
                return true;
            });
        }

        Preference importConfigPref = findPref("backup_import_config");
        if (importConfigPref != null) {
            importConfigPref.setOnPreferenceClickListener(preference -> {
                importBackupLauncher.launch(new String[]{"application/json", "text/plain", "*/*"});
                return true;
            });
        }
    }

    /*
     * Checks if the internal copy of the TLS certificate is found.
     * */
    private boolean isCertFileFound(String filename) {
        try {
            File cacheFile = new File(App.getAppContext().getCacheDir(), filename);
            long fileSize = cacheFile.length();
            return fileSize != 0;
        } catch (Exception e) {
            return false;
        }
    }

    /*
     * Validates a passive data port boundary: 0 (automatic) or 1024..65535.
     * Returns null when invalid so the caller can reject the edit without crashing.
     */
    @Nullable
    private String validatePasvPortValue(@Nullable String newValue, String defaultPortValue) {
        String raw = newValue == null ? "" : newValue.trim();
        String port = raw.isEmpty() ? defaultPortValue : raw;
        try {
            int parsed = Integer.parseInt(port);
            if (parsed == 0 || (parsed >= 1024 && parsed <= 65535)) {
                return String.valueOf(parsed);
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    private void copyPrimaryServerAddress() {
        Context context = getContext();
        if (context == null) return;
        String primaryUrl = FsNotification.getPrimaryFtpUrl();
        if (primaryUrl == null) {
            Toast.makeText(context, R.string.running_summary_failed_to_get_ip_address,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager clipboard =
                (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("FTP URL", primaryUrl));
            Toast.makeText(context, getString(R.string.server_address_copied, primaryUrl),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void copyWebCompanionAddress() {
        Context context = getContext();
        if (context == null) return;
        String webUrl = FsNotification.getWebCompanionUrl();
        if (webUrl == null) {
            Toast.makeText(context, R.string.running_summary_failed_to_get_ip_address,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager clipboard =
                (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Web URL", webUrl));
            Toast.makeText(context, getString(R.string.server_address_copied, webUrl),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshAllMainPrefs() {
        if (!isAdded()) return;
        TwoStatePreference webPref = findPref("enable_web_companion");
        if (webPref != null) {
            webPref.setChecked(FsSettings.isWebCompanionEnabled());
        }
        updateRunningState();
        updateUsersPref();
        updateAllowedFoldersPref();
        updateServerProblemPref();
    }

    /*
    * Keeping private.
    * Puts reworked set to FTPS allow deny list.
    * */
    private void putAllowList(Set<String> newList) {
        sp.edit().putStringSet("AllowIPs", newList).apply();
    }

    /*
     * Keeping private.
     * Puts reworked set to FTPS protocol list.
     * */
    private void putProtocolList(Set<String> newList) {
        sp.edit().putStringSet("FTPSProtocolList", newList).apply();
    }

    /*
     * Updates the allow/deny list pref. For use after other settings have made changes.
     * Eg Manually add an IP to the list from another setting. Have to then upload the list pref here.
     * */
    private void updateIPListWithChangesFromOtherSettings() {
        MultiSelectListPreference ipList1 = findPref("ip_list");
        if (ipList1 == null) return;
        Set<String> list1 = FsSettings.getIPList();
        Set<String> allowList1 = FsSettings.getAllowList();
        CharSequence[] cs1 = new CharSequence[0];
        cs1 = list1.toArray(cs1);
        Arrays.sort(cs1);
        ipList1.setEntries(cs1);
        ipList1.setEntryValues(cs1);
        ipList1.setDefaultValue(allowList1);
    }

    /*
     * Opens the Android file picker for importing the user provided TLS certificate.
     * Returns false when there is no picker to open, a TV may have none.
     * */
    private boolean startIntentForCertificateFile(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, requestCode);
            return true;
        } catch (ActivityNotFoundException e) {
            Cat.e("No document picker to import a certificate with");
            return false;
        }
    }

    /**
     * The switch shows whether Android will really display our notification, so switching it
     * on means asking the system, and switching it off means sending the user to the system
     * settings: an app can neither revoke its own permission nor hide the notification of a
     * running foreground service.
     */
    private void onServerNotificationToggled() {
        final Context context = getActivity();
        if (context == null) return;
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            openNotificationSettings(context);
        } else if (Build.VERSION.SDK_INT >= 33 && canRequestPostNotifications()) {
            sp.edit().putBoolean("post_notifications_requested", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    POST_NOTIFICATIONS_REQUEST_CODE);
        } else {
            openNotificationSettings(context);
        }
    }

    /**
     * The system shows its dialog once, after that requestPermissions is silently ignored.
     * shouldShowRequestPermissionRationale can not tell "never asked" from "denied for
     * good", both are false, hence the stored flag.
     */
    @RequiresApi(api = 33)
    private boolean canRequestPostNotifications() {
        if (!sp.getBoolean("post_notifications_requested", false)) return true;
        return shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS);
    }

    /**
     * ACTION_APP_NOTIFICATION_SETTINGS is only public since API 26, fallback if needed
     */
    private void openNotificationSettings(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName()));
                return;
            } catch (ActivityNotFoundException e) {
                Cat.e("No notification settings screen, falling back on the app details");
            }
        }
        // fallback if above call did not work, show app details settings, contains notification
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.getPackageName(), null)));
    }

    /**
     * Read the state of the switch from the system, the only place it is kept.
     */
    private void updateServerNotificationPref() {
        TwoStatePreference serverNotificationPref = findPref("show_server_notification");
        if (serverNotificationPref == null) return;
        final Context context = serverNotificationPref.getContext();
        final boolean enabled = NotificationManagerCompat.from(context).areNotificationsEnabled();
        // Android suppressed our notification while it was not allowed and does not bring it
        // back on its own, so post it again now that it may be shown.
        if (enabled && !serverNotificationPref.isChecked() && FsService.isRunning()) {
            NotificationManagerCompat.from(context).notify(FsNotification.NOTIFICATION_ID,
                    FsNotification.setupNotification(context));
        }
        serverNotificationPref.setChecked(enabled);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        if (requestCode == POST_NOTIFICATIONS_REQUEST_CODE) {
            // Denying is fine, the server runs either way
            updateServerNotificationPref();
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        updateRunningState();
        updateUsersPref();
        updateAllowedFoldersPref();
        updateServerNotificationPref();
        updateServerProblemPref();

        Cat.d("onResume: Registering the FTP server actions");
        IntentFilter filter = new IntentFilter();
        filter.addAction(FsService.ACTION_STARTED);
        filter.addAction(FsService.ACTION_STOPPED);
        filter.addAction(FsService.ACTION_FAILEDTOSTART);
        filter.addAction(FsService.ACTION_PROBLEM_CHANGED);
        filter.addAction(TransferMonitor.ACTION_STATS_UPDATED);

        // Our own actions only, so no other app can drive the screen state.
        ContextCompat.registerReceiver(requireActivity(), mFsActionsReceiver, filter,
                ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override
    public void onPause() {
        super.onPause();

        Cat.v("onPause: Unregistering the FTPServer actions");
        mHandler.removeCallbacksAndMessages(null);
        requireActivity().unregisterReceiver(mFsActionsReceiver);
    }

    @Override
    public void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent resultData) {
        Cat.d("onActivityResult called");
        // The folder picker used to be answered here, for the "write external storage" checkbox.
        // It lives in AllowedFoldersFragment now, so only the certificate pickers are left.
        if (requestCode == PICK_CERT_FILE_JKS && resultCode == Activity.RESULT_OK) {
            Uri uri = resultData.getData();
            if (uri == null) return;
            importCertFromIntentResult(uri, "storej.jks", "certKeyStore");
        } else if (requestCode == PICK_CERT_FILE_BKS && resultCode == Activity.RESULT_OK) {
            Uri uri = resultData.getData();
            if (uri == null) return;
            importCertFromIntentResult(uri, "storeb.bks", "certTrustStore");
        }
    }

    /*
     * Imports the user provided certificate file on a background thread, tests it, and updates UI.
     * */
    private void importCertFromIntentResult(Uri uri, String certFilename, String certPrefKey) {
        new Thread(() -> {
            importCertFile(uri, certFilename);
            final boolean found = isCertFileFound(certFilename);
            final boolean hasPass = found && FTPSSockets.getCertPass().length > 0;
            final boolean trustGood = hasPass && FTPSSockets.checkTrustStore();
            final boolean keyGood = trustGood && FTPSSockets.checkKeyStore();
            mHandler.post(() -> {
                if (!isAdded()) return;
                CheckBoxPreference certPref = findPref(certPrefKey);
                if (certPref == null) return;
                if (found) {
                    certPref.setSummary(getString(R.string.found_check));
                    if (trustGood) {
                        certPref.setSummary(getString(R.string.found_check_green));
                        if (keyGood) {
                            EditTextPreference certPass = findPref("certPassword");
                            if (certPass != null && certPass.getSummary() != null) {
                                String s = certPass.getSummary().toString();
                                if (!s.isEmpty()) {
                                    certPass.setSummary(getString(R.string.found_check_green) + s.substring(1));
                                }
                            }
                        }
                    }
                    FsService.restart();
                } else {
                    certPref.setChecked(false);
                    certPref.setSummary(getString(R.string.found_x));
                }
            });
        }, "SwiFTP-CertImport").start();
    }

    /*
     * Copies the user provided certificate file to app cache
     * Just going to do on UI thread as responsiveness is great. Only a small amount of kb.
     * */
    private void importCertFile(Uri uri, String filename) {
        FileOutputStream fos = null;
        BufferedInputStream br = null;
        try (InputStream is = App.getAppContext().getContentResolver().openInputStream(uri)) {
            br = new BufferedInputStream(is);
            File cacheFile = new File(App.getAppContext().getCacheDir(), filename);
            fos = new FileOutputStream(cacheFile);
            byte[] buffer = new byte[1024];
            int count;
            while ((count = br.read(buffer)) != -1) {
                fos.write(buffer, 0, count);
            }
            br.close();
        } catch (Exception e) {
            //
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (IOException e) {
                    //
                }
            }
            if (br != null) {
                try {
                    br.close();
                } catch (IOException e) {
                    //
                }
            }
        }
    }

    /**
     * Update the summary for the allowed folders, which is the one line telling the user what
     * the server can actually reach. Either the device serves all of the card by itself, or the
     * folders that have been chosen, or nothing has been chosen yet and the server cannot serve
     * anything at all.
     *
     * That last case is the one the FIX button is for. It is the same state CmdPASS refuses a
     * login for, and the only person who can undo it is the one holding the device, since a
     * folder can be granted nowhere else.
     */
    private void updateAllowedFoldersPref() {
        FixablePreference allowedFoldersPref = findPref("allowed_folders");
        if (allowedFoldersPref == null) return;
        StorageAccessMode mode = StorageAccessModeStore.current();
        List<String> names = AllowedFolders.names();
        boolean nothingIsShared = false;
        if (mode == StorageAccessMode.SELECTED_FOLDERS && !names.isEmpty()) {
            allowedFoldersPref.setSummary(TextUtils.join(", ", names));
        } else if (mode == StorageAccessMode.ALL_FILES && Util.hasFullSdCardAccess()) {
            allowedFoldersPref.setSummary(R.string.allowed_folders_full_access);
        } else if (FullAccessRequest.isOnlyChoice(requireContext())) {
            allowedFoldersPref.setSummary(R.string.allowed_folders_allow_access);
            nothingIsShared = true;
        } else if (mode == StorageAccessMode.SELECTED_FOLDERS) {
            allowedFoldersPref.setSummary(R.string.allowed_folders_choose);
            nothingIsShared = true;
        } else {
            allowedFoldersPref.setSummary(R.string.allowed_folders_choose_access);
            nothingIsShared = true;
        }
        allowedFoldersPref.setShowFix(nothingIsShared);
    }

    /**
     * Update the summary for the users. When there are no users, ask to add at least one user.
     * When there is one user, display helpful message about user/password. When there are
     * multiple users, refer to the list. Show FIX when neither a named user nor anonymous login
     * is available, because no client could authenticate in that state.
     */
    private void updateUsersPref() {
        FixablePreference manageUsersPref = findPref("manage_users");
        if (manageUsersPref == null) return;
        List<FtpUser> users = UserStore.INSTANCE.users();
        boolean anonymousAllowed = FsSettings.allowAnonymous();
        int activeGuests = TempGuestStore.activeGuests().size();
        int enabledCount = 0;
        for (FtpUser u : users) {
            if (u.getEnabled()) enabledCount++;
        }
        String summary;
        switch (users.size()) {
            case 0:
                summary = getString(R.string.manage_users_no_users);
                break;
            case 1:
                FtpUser user = users.get(0);
                String permLabel = permissionLabel(user.accessPermission());
                summary = user.getEnabled()
                        ? user.getUsername() + " (" + permLabel + ")"
                        : user.getUsername() + " (" + getString(R.string.user_disabled_tag) + ")";
                break;
            default:
                summary = getString(R.string.manage_users_count_summary, enabledCount, users.size());
        }
        if (activeGuests > 0) {
            summary = summary + " · " + getString(R.string.manage_users_guest_badge, activeGuests);
        }
        // anonymous is edited on that same screen, so it has to show up here as well
        if (anonymousAllowed) {
            manageUsersPref.setSummary(getString(R.string.manage_users_with_anonymous, summary));
        } else {
            manageUsersPref.setSummary(summary);
        }
        manageUsersPref.setShowFix(!UserStore.hasAnyActiveLogin());
        // a user kept in a folder that is not shared any more is refused, so it belongs here
        // rather than only on the screen behind this line
        List<FtpUser> stranded = UserStore.INSTANCE.strandedUsers();
        if (!stranded.isEmpty()) {
            manageUsersPref.setSummary(getString(R.string.manage_users_folder_not_shared,
                    stranded.get(0).getUsername()));
            manageUsersPref.setShowFix(true);
        }
    }

    private String permissionLabel(UserPermission permission) {
        if (permission == UserPermission.READ_ONLY) {
            return getString(R.string.user_perm_read_only);
        } else if (permission == UserPermission.UPLOAD_ONLY) {
            return getString(R.string.user_perm_upload_only);
        }
        return getString(R.string.user_perm_read_write);
    }

    /**
     * Display helpful status, endpoints, and live traffic metrics in the top dashboard card.
     */
    private void updateRunningState() {
        ServerDashboardPreference dashboard = findPref("server_dashboard");
        if (dashboard == null) return;
        String activeProfile = FsSettings.getActiveProfileName();
        if (FsService.isRunning()) {
            failureSummary = 0;
            List<InetAddress> ipv4s = LocalNetwork.getAllAddresses();
            List<InetAddress> ipv6s = LocalNetwork.getAllIpv6Addresses();
            String statusTitle = activeProfile.isEmpty()
                    ? getString(R.string.dashboard_status_running)
                    : getString(R.string.dashboard_status_running_profile, activeProfile);
            if (ipv4s.isEmpty() && ipv6s.isEmpty()) {
                Cat.v("Unable to retrieve wifi ip address");
                dashboard.updateState(
                        true,
                        statusTitle,
                        getString(R.string.running_summary_failed_to_get_ip_address),
                        null,
                        null,
                        null);
                return;
            }
            int port = FsSettings.getPortNumber();
            String ftpAddr = FsNotification.getServerAddressText();
            if ("-".equals(ftpAddr) && !ipv6s.isEmpty()) {
                ftpAddr = FsNotification.formatFtpUrl(ipv6s.get(0), port);
            }
            int extraCount = ipv4s.isEmpty()
                    ? Math.max(0, ipv6s.size() - 1)
                    : Math.max(0, ipv4s.size() - 1) + ipv6s.size();
            if (extraCount > 0) {
                ftpAddr = ftpAddr + "  " + getString(R.string.dashboard_more_interfaces, extraCount);
            }

            String webAddr = null;
            if (FsService.isWebCompanionRunning()) {
                String webUrl = FsNotification.getWebCompanionUrl();
                if (webUrl != null) {
                    webAddr = getString(R.string.dashboard_web_address_line, webUrl);
                }
            }

            TrafficSnapshot snap = TransferMonitor.snapshot();
            StringBuilder metrics = new StringBuilder(getString(
                    R.string.dashboard_live_metrics,
                    snap.getActiveClients(),
                    TransferMonitor.formatSpeed(snap.getUploadBytesPerSec()),
                    TransferMonitor.formatSpeed(snap.getDownloadBytesPerSec()),
                    TransferMonitor.formatBytes(snap.getTotalUploadBytes() + snap.getTotalDownloadBytes())));
            if (!snap.getLastFileName().isEmpty()) {
                metrics.append('\n').append(getString(
                        R.string.dashboard_last_transfer,
                        snap.getLastDirection(),
                        snap.getLastFileName()));
            }
            dashboard.updateState(
                    true,
                    statusTitle,
                    getString(R.string.dashboard_tap_address_hint),
                    ftpAddr,
                    webAddr,
                    metrics.toString());
        } else {
            String statusTitle = activeProfile.isEmpty()
                    ? getString(R.string.dashboard_status_stopped)
                    : getString(R.string.dashboard_status_stopped_profile, activeProfile);
            String subtitle;
            if (failureSummary != 0) {
                subtitle = getString(failureSummary);
                // Cleared on a timer rather than on the next broadcast, because the next
                // broadcast is the ACTION_STOPPED that trails the failure.
                mHandler.postDelayed(() -> {
                    if (!isAdded()) return;
                    failureSummary = 0;
                    updateRunningState();
                }, FAILURE_SHOWN_MS);
            } else {
                subtitle = getString(R.string.running_summary_stopped);
            }
            dashboard.updateState(false, statusTitle, subtitle, null, null, null);
        }
    }

    /**
     * Show whatever is currently wrong with the server, or hide the row when nothing is. The
     * problem is asked for rather than taken from the broadcast, so a problem raised while this
     * screen was closed still shows up when it opens.
     *
     * The server reports which problem it hit and the numbers that go in it, never a sentence:
     * the wording belongs here, in the string table, where it can be translated and where the
     * server package needs no Context.
     */
    private void updateServerProblemPref() {
        Preference problemPref = findPref("server_problem");
        if (problemPref == null) return;
        ServerProblem problem = FsService.getProblem();
        problemPref.setVisible(problem != null);
        if (problem != null) {
            problemPref.setSummary(describe(problem, FsService.getProblemArgs()));
        }
    }

    /** The one line shown for a problem: our sentence, the server's numbers. */
    private String describe(ServerProblem problem, Object[] args) {
        return getString(messageOf(problem), args);
    }

    /** Package private for the harness: every case must map to a string that fits its arguments. */
    static int messageOf(ServerProblem problem) {
        return switch (problem) {
            case NOTHING_SHARED -> R.string.server_problem_nothing_shared;
            case NO_USERS -> R.string.server_problem_no_users;
            case USER_FOLDER_NOT_SHARED -> R.string.server_problem_user_folder_not_shared;
            case DATA_NOT_SET_UP -> R.string.server_problem_data_not_set_up;
            case DATA_CONNECT_FAILED -> R.string.server_problem_data_connect_failed;
            case DATA_TLS_FAILED_ACTIVE -> R.string.server_problem_data_tls_failed_active;
            case DATA_NO_CONNECTION -> R.string.server_problem_data_no_connection;
            case DATA_ACCEPT_FAILED -> R.string.server_problem_data_accept_failed;
            case DATA_TLS_FAILED_PASSIVE -> R.string.server_problem_data_tls_failed_passive;
            case DATA_SOCKET ->  R.string.server_problem_data_socket;
        };
    }

    /**
     * This receiver will check FTPServer.ACTION* messages and will update the button,
     * running_state, if the server is running and will also display at what url the
     * server is running.
     */
    BroadcastReceiver mFsActionsReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Cat.v("action received: " + intent.getAction());
            if (intent.getAction() == null) {
                return;
            }
            if (intent.getAction().equals(TransferMonitor.ACTION_STATS_UPDATED)) {
                updateRunningState();
                return;
            }
            if (intent.getAction().equals(FsService.ACTION_PROBLEM_CHANGED)) {
                // Not a start failure, just a (hopefully solvable) problem the switch stays!
                updateServerProblemPref();
                return;
            }
            // remove all pending callbacks
            mHandler.removeCallbacksAndMessages(null);
            // Record the reason before repainting: run() calls stopSelf() before it
            // broadcasts, so ACTION_STOPPED lands a few milliseconds behind
            // ACTION_FAILEDTOSTART and repaints over it.
            if (intent.getAction().equals(FsService.ACTION_FAILEDTOSTART)) {
                failureSummary = summaryFor(intent);
            }
            // action will be ACTION_STARTED, ACTION_STOPPED or ACTION_FAILEDTOSTART
            updateRunningState();
            // Stopping the server clears its problems, so repaint that too
            updateServerProblemPref();
        }
    };

    /**
     * "Failed to start" on its own sends people looking for a bug in the app. Say which of the
     * three it was, above all mobile data, where the phone has a connection that plainly works
     * and no client can use it.
     */
    private static int summaryFor(Intent intent) {
        switch (intent.getIntExtra(FsService.EXTRA_FAILURE, FsService.FAILURE_NO_NETWORK)) {
            case FsService.FAILURE_MOBILE_ONLY:
                return R.string.running_summary_failed_mobile_only;
            case FsService.FAILURE_PORT:
                return R.string.running_summary_failed_port;
            default:
                return R.string.running_summary_failed_no_network;
        }
    }

    @SuppressWarnings({"unchecked"})
    protected <T extends Preference> T findPref(CharSequence key) {
        return (T) findPreference(key);
    }

}

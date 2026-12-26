// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Resolves the app display language strictly from the FIRST entry of the system
 * preferred language list:
 * - primary language subtag == "zh" (zh-CN, zh-SG, zh-Hans, zh-Hant, zh-TW, zh-HK, zh-MO, etc.)
 *   -> Simplified Chinese (Locale.SIMPLIFIED_CHINESE)
 * - "en", any non-"zh" language, or unavailable/empty -> English (Locale.ENGLISH)
 *
 * Secondary entries in the system locale list are never consulted so [en-US, zh-CN]
 * and [ja-JP, zh-TW] stay in English, while [zh-TW, en-US] resolves to Simplified Chinese.
 */
public final class AppLanguageHelper {

    private AppLanguageHelper() {
    }

    @Nullable
    public static Locale getSystemPrimaryLocale() {
        Resources sysRes = Resources.getSystem();
        if (sysRes == null) {
            return null;
        }
        Configuration sysConfig = sysRes.getConfiguration();
        if (sysConfig == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            LocaleList list = sysConfig.getLocales();
            if (list != null && !list.isEmpty()) {
                return list.get(0);
            }
            return null;
        }
        @SuppressWarnings("deprecation")
        Locale legacy = sysConfig.locale;
        return legacy;
    }

    @NonNull
    public static Locale resolveTargetLocale(@Nullable List<Locale> preferredLocales) {
        if (preferredLocales == null || preferredLocales.isEmpty()) {
            return Locale.ENGLISH;
        }
        return resolveTargetLocale(preferredLocales.get(0));
    }

    @NonNull
    public static Locale resolveTargetLocale(@Nullable Locale primaryLocale) {
        if (primaryLocale == null) {
            return Locale.ENGLISH;
        }
        String languageTag = primaryLocale.toLanguageTag();
        String lang = primaryLocale.getLanguage();
        String candidate = (lang != null && !lang.trim().isEmpty()) ? lang : languageTag;
        if (candidate == null) {
            return Locale.ENGLISH;
        }
        String normalized = candidate.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        int sep = normalized.indexOf('-');
        if (sep > 0) {
            normalized = normalized.substring(0, sep);
        }
        if ("zh".equals(normalized)) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        return Locale.ENGLISH;
    }

    @NonNull
    public static Locale resolveSystemTargetLocale() {
        Locale primary = getSystemPrimaryLocale();
        return resolveTargetLocale(primary != null
                ? Collections.singletonList(primary)
                : Collections.emptyList());
    }

    public static boolean isChinesePrimary() {
        return "zh".equals(resolveSystemTargetLocale().getLanguage());
    }

    @NonNull
    public static Context wrap(@NonNull Context base) {
        Locale target = resolveSystemTargetLocale();
        Configuration override = new Configuration();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            override.setLocales(new LocaleList(target));
        } else {
            override.setLocale(target);
        }
        override.setLayoutDirection(target);
        return base.createConfigurationContext(override);
    }

    public static void applyToDefaultLocale() {
        Locale target = resolveSystemTargetLocale();
        if (!target.equals(Locale.getDefault())) {
            Locale.setDefault(target);
        }
    }

    /**
     * Per-service cache for localized Resources without mutating the Service base Context token,
     * while staying responsive to live locale, DayNight uiMode, fontScale, and DPI changes.
     */
    public static final class LocalizedResourcesCache {
        private String lastKey;
        private Resources cachedResources;

        @NonNull
        public synchronized Resources get(@NonNull Context baseContext,
                                          @NonNull Resources fallbackResources) {
            Locale target = resolveSystemTargetLocale();
            Configuration baseCfg = fallbackResources.getConfiguration();
            String key = target.toLanguageTag()
                    + "|" + (baseCfg.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    + "|" + baseCfg.densityDpi
                    + "|" + baseCfg.fontScale;
            if (cachedResources != null && key.equals(lastKey)) {
                return cachedResources;
            }
            Configuration override = new Configuration(baseCfg);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                override.setLocales(new LocaleList(target));
            } else {
                override.setLocale(target);
            }
            override.setLayoutDirection(target);
            Context localized = baseContext.createConfigurationContext(override);
            cachedResources = localized.getResources();
            lastKey = key;
            return cachedResources;
        }
    }
}

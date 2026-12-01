// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.content.ContentResolver;
import android.provider.Settings;

/**
 * Reads of public system settings that never throw: Android may refuse an
 * app a setting it reads only for the report, which must not end the check.
 */
public final class SystemSettings {
    private SystemSettings() {
    }

    public static int globalInt(ContentResolver resolver, String name, int fallback) {
        try {
            return Settings.Global.getInt(resolver, name, fallback);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public static String secure(ContentResolver resolver, String name) {
        try {
            return String.valueOf(Settings.Secure.getString(resolver, name));
        } catch (RuntimeException e) {
            return "(not readable: " + e.getClass().getSimpleName() + ")";
        }
    }

    public static String system(ContentResolver resolver, String name) {
        try {
            return String.valueOf(Settings.System.getString(resolver, name));
        } catch (RuntimeException e) {
            return "(not readable: " + e.getClass().getSimpleName() + ")";
        }
    }
}

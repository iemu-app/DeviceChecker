// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.util.List;

/** Which activities handle an intent, and steering it to iDroid's own handler. */
public final class Intents {
    /** iDroid's host services, which hand camera, preview, links and shares to iOS. */
    public static final String HOST_PACKAGE = "app.iemu.idroid.host";
    /** The image's "iOS browser", which hands http(s) links to the device's default browser. */
    public static final String BROWSER_PACKAGE = "app.iemu.idroid.browser";

    private Intents() {
    }

    public static List<ResolveInfo> handlers(Context context, Intent intent) {
        PackageManager packages = context.getPackageManager();
        if (Build.VERSION.SDK_INT >= 33) {
            return packages.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY));
        }
        return legacyHandlers(packages, intent);
    }

    @SuppressWarnings("deprecation")
    private static List<ResolveInfo> legacyHandlers(PackageManager packages, Intent intent) {
        return packages.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
    }

    /** "app.iemu.idroid.host/.CameraActivity, …", or "none". */
    public static String describe(List<ResolveInfo> handlers) {
        if (handlers.isEmpty()) return "none";
        StringBuilder text = new StringBuilder();
        for (ResolveInfo info : handlers) {
            text.append(text.length() == 0 ? "" : ", ")
                    .append(new ComponentName(info.activityInfo.packageName, info.activityInfo.name).flattenToShortString());
        }
        return text.toString();
    }

    /**
     * Sends the intent to iDroid's own handler when it is among the handlers,
     * so a second app that handles the same intent cannot take the check over.
     * Returns whether it did.
     */
    public static boolean preferHost(Intent intent, List<ResolveInfo> handlers) {
        return prefer(intent, handlers, HOST_PACKAGE);
    }

    /** Sends the intent to {@code packageName}'s handler when it is among the handlers. */
    public static boolean prefer(Intent intent, List<ResolveInfo> handlers, String packageName) {
        for (ResolveInfo info : handlers) {
            if (packageName.equals(info.activityInfo.packageName)) {
                intent.setComponent(new ComponentName(info.activityInfo.packageName, info.activityInfo.name));
                return true;
            }
        }
        return false;
    }
}

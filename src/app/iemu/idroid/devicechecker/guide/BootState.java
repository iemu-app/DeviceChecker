// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.util.Shell;

import org.json.JSONObject;

/**
 * What the boot under way was started with, as an app can see it: the
 * network mode iDroid named on the kernel command line, the Root switch (with
 * root off iDroid disables the KernelSU manager for the person), and the end
 * of the boot BootReceiver recorded.
 */
public final class BootState {
    public static final String MANAGER = "com.resukisu.resukisu";
    private static final String NET_MODE = "ro.boot.kernarium.net_mode";

    private BootState() {
    }

    /** host, tproxy or null; an unset or unreadable property is host, iDroid's default. */
    public static String netMode() {
        String mode = Shell.getprop(NET_MODE);
        return mode.isEmpty() || mode.startsWith("(") ? "host" : mode;
    }

    /** Whether the KernelSU manager is installed and enabled: iDroid's Root switch is on. */
    public static boolean rootOn(Context context) {
        try {
            return context.getPackageManager().getApplicationInfo(MANAGER, 0).enabled;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Android's count of boots, which tells one boot's record from the last one's. */
    public static int bootCount(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    /** The record of the boot under way, or null when DeviceChecker did not see it finish. */
    public static JSONObject thisBoot(Context context, Store store) {
        JSONObject boot = store.object(Store.BOOT);
        if (boot == null || boot.optInt("count", -2) != bootCount(context)) return null;
        return boot;
    }
}

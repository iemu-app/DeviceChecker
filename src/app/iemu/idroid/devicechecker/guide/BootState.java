// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

import android.content.Context;
import android.provider.Settings;

import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.util.Shell;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the boot under way was started with, as an app can see it: the
 * network mode iDroid named on the kernel command line, the Root switch as su
 * shows it, and the end of the boot BootReceiver recorded.
 */
public final class BootState {
    /**
     * The official KernelSU manager, an ordinary app the host places at the
     * first start with Root on; the person may delete it or install it again.
     */
    public static final String MANAGER = "me.weishu.kernelsu";
    private static final String NET_MODE = "ro.boot.kernarium.net_mode";

    /**
     * iDroid's Root switch as DeviceChecker can tell it. The switch is a kernel
     * parameter no app can read, and KernelSU's su answers DeviceChecker only
     * once the person allowed it in the manager, so Root is on when su gives
     * root, off when su fails although the manager allowed DeviceChecker
     * before (the manager keeps that across boots), and unknown otherwise.
     */
    public enum Root {
        ON("on"),
        OFF("off"),
        UNKNOWN("unknown");

        /** The state in the report and the boot record. */
        public final String report;

        Root(String report) {
            this.report = report;
        }

        public static Root parse(String text) {
            for (Root root : values()) if (root.report.equals(text)) return root;
            return UNKNOWN;
        }
    }

    private BootState() {
    }

    /** host, tproxy or null; an unset or unreadable property is host, iDroid's default. */
    public static String netMode() {
        String mode = Shell.getprop(NET_MODE);
        return mode.isEmpty() || mode.startsWith("(") ? "host" : mode;
    }

    /** Whether an su outcome is a root shell. */
    public static boolean gaveRoot(Shell.Outcome su) {
        return su.exit == 0 && su.output.contains("uid=0");
    }

    /**
     * What an su outcome of this boot (RootProbe.su) says of the Root switch,
     * remembered for the boot. A root shell also records that the manager
     * allows DeviceChecker; su that ran out of time or never answered says
     * nothing.
     */
    public static Root root(Context context, Store store, Shell.Outcome su) {
        Root root;
        if (gaveRoot(su)) {
            if (store.object(Store.SU_ALLOWED) == null) {
                try {
                    store.putObject(Store.SU_ALLOWED, new JSONObject().put("at", System.currentTimeMillis()));
                } catch (JSONException ignored) {
                    // Not recorded: the next root shell records it.
                }
            }
            root = Root.ON;
        } else if (su.timedOut || su.exit == RootProbe.NO_ANSWER) {
            root = Root.UNKNOWN;
        } else {
            root = store.object(Store.SU_ALLOWED) != null ? Root.OFF : Root.UNKNOWN;
        }
        if (root != Root.UNKNOWN) remember(context, store, root);
        return root;
    }

    /**
     * The Root switch of the boot under way: what su showed earlier in this
     * boot, or what it shows now. Not on the main thread.
     */
    public static Root root(Context context, Store store) throws InterruptedException {
        Root known = knownRoot(context, store);
        if (known != Root.UNKNOWN) return known;
        return root(context, store, RootProbe.su(context));
    }

    /** What su showed of this boot's Root switch so far, without running it: UNKNOWN before it showed anything. */
    public static Root knownRoot(Context context, Store store) {
        JSONObject seen = store.object(Store.ROOT);
        int count = bootCount(context);
        if (seen == null || count < 0 || seen.optInt("count", -2) != count) return Root.UNKNOWN;
        return Root.parse(seen.optString("root"));
    }

    /** The switch cannot change during a boot, so what su showed holds until the next one. */
    private static void remember(Context context, Store store, Root root) {
        int count = bootCount(context);
        if (count < 0 || knownRoot(context, store) == root) return;
        try {
            store.putObject(Store.ROOT, new JSONObject().put("count", count).put("root", root.report));
        } catch (JSONException ignored) {
            // Not remembered: the next question runs su again.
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

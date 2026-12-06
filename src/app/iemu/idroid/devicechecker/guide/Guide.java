// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.util.Shell;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The guided run: the checks of this build's device test in order, grouped
 * by the iDroid settings each group needs. The run goes on from the first
 * step without a result since the guided run began; before a group whose
 * settings the boot does not have, it tells the person what to change and
 * stops, and the next run goes on from there after the restart. At the end
 * the person copies the results as text.
 */
public final class Guide {
    /** The build this plan tests, in the copied results. */
    public static final String ROUND = "r97";

    private static final Needs STANDARD = new Needs("host", null, false);
    private static final Needs VPN_AND_ROOT = new Needs("tproxy", Boolean.TRUE, true);
    private static final Needs OFFLINE_NO_ROOT = new Needs("null", Boolean.FALSE, false);
    private static final Needs STANDARD_AGAIN = new Needs("host", null, false);

    private static final Map<String, Needs> STEPS = new LinkedHashMap<>();

    static {
        // With the usual settings: what needs only the person and iOS.
        for (String id : new String[] {"build_seeds", "build_look", "build_keyboard_delete", "build_side_keys",
                "spell_checker", "voiceover", "build_voiceover_apps", "screen_capture", "build_captures",
                "build_daily_use", "build_arm32", "network", "network_metered", "build_cellular", "vpn_consent"}) {
            STEPS.put(id, STANDARD);
        }
        // One restart: VPN compatible and Root on; its boot is the timed one
        // and the first with Root on. DuckDuckGo, the browser the steps before
        // use, goes last, before the next restart.
        for (String id : new String[] {"build_boot", "build_root_first_start", "build_vpn_mode",
                "build_vpn_consent_vpn", "build_root_on", "build_root_manager_reinstall", "build_seed_uninstall"}) {
            STEPS.put(id, VPN_AND_ROOT);
        }
        // Another restart: no network and Root off; DuckDuckGo must still be gone.
        for (String id : new String[] {"build_seed_gone", "build_no_network", "build_root_off"}) {
            STEPS.put(id, OFFLINE_NO_ROOT);
        }
        // Back to the usual settings, with the internet to install DuckDuckGo again.
        for (String id : new String[] {"build_standard_again", "build_seed_reinstall"}) STEPS.put(id, STANDARD_AGAIN);
    }

    private Guide() {
    }

    /** The step ids in order. */
    public static List<String> steps() {
        return Collections.unmodifiableList(new ArrayList<>(STEPS.keySet()));
    }

    public static boolean isStep(String id) {
        return STEPS.containsKey(id);
    }

    public static Needs needs(String id) {
        return STEPS.get(id);
    }

    // The run's state.

    /** When the guided run began; 0 before it did. */
    public static long startedAt(Store store) {
        JSONObject guide = store.object(Store.GUIDE);
        return guide == null || !ROUND.equals(guide.optString("round")) ? 0 : guide.optLong("started_at");
    }

    /** Begins a guided run (again): earlier results stop counting, and boots are recorded. */
    public static void begin(Context context, Store store) {
        try {
            store.putObject(Store.GUIDE, new JSONObject().put("round", ROUND).put("started_at", System.currentTimeMillis()));
        } catch (JSONException ignored) {
            // A run without a start: every result counts as before.
        }
        recordBoots(context, true);
    }

    /** Stops recording boots once nothing of the guided run is left. */
    public static void end(Context context) {
        recordBoots(context, false);
    }

    private static void recordBoots(Context context, boolean on) {
        context.getPackageManager().setComponentEnabledSetting(new ComponentName(context, BootReceiver.class),
                on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }

    /** Whether a step's result belongs to this guided run. */
    public static boolean done(Store store, Result result) {
        long started = startedAt(store);
        return started != 0 && result != null && result.finishedAt >= started;
    }

    // The boot.

    /** How the boot under way suits a group. */
    public enum Fit {
        /** It has what the group needs. */
        MET,
        /** It lacks something the group needs: the person restarts with it, or skips the group. */
        UNMET,
        /**
         * It has the network and the boot the group needs, and su cannot tell
         * the Root switch yet: the person says whether this start has the
         * group's Root setting, and the group's Root steps check it.
         */
        ROOT_UNKNOWN
    }

    /** How the boot under way suits the group. May run su, so not on the main thread. */
    public static Fit fit(Context context, Store store, Needs needs) throws InterruptedException {
        if (needs.netMode != null && !needs.netMode.equals(BootState.netMode())) return Fit.UNMET;
        if (needs.freshBoot) {
            JSONObject boot = BootState.thisBoot(context, store);
            if (boot == null || boot.optLong("at") < startedAt(store)) return Fit.UNMET;
        }
        if (needs.root == null) return Fit.MET;
        BootState.Root root = BootState.root(context, store);
        if (root == BootState.Root.UNKNOWN) return Fit.ROOT_UNKNOWN;
        return (root == BootState.Root.ON) == needs.root ? Fit.MET : Fit.UNMET;
    }

    /** What the person changes in iDroid and does for a group the boot does not suit. */
    public static CharSequence instructions(Context context, Needs needs) {
        CharSequence settings = settings(context, needs);
        if (settings.length() == 0) return context.getString(R.string.guide_restart_only);
        return context.getString(R.string.guide_restart_with, settings);
    }

    /**
     * For a group whose Root setting su cannot tell yet: the group's settings,
     * and that the person says whether this start has them.
     */
    public static CharSequence rootQuestion(Context context, Needs needs) {
        return context.getString(Boolean.TRUE.equals(needs.root) ? R.string.guide_root_unknown_on
                : R.string.guide_root_unknown_off, settings(context, needs));
    }

    private static CharSequence settings(Context context, Needs needs) {
        StringBuilder settings = new StringBuilder();
        if (needs.netMode != null) {
            int mode = "tproxy".equals(needs.netMode) ? R.string.guide_net_vpn
                    : "null".equals(needs.netMode) ? R.string.guide_net_none : R.string.guide_net_standard;
            settings.append(context.getString(R.string.guide_setting_network, context.getString(mode)));
        }
        if (needs.root != null) {
            if (settings.length() > 0) settings.append(context.getString(R.string.guide_setting_separator));
            settings.append(context.getString(needs.root ? R.string.guide_setting_root_on : R.string.guide_setting_root_off));
        }
        return settings;
    }

    /** The boot's settings as far as DeviceChecker knows them without running su, for the results. */
    public static String seen(Context context, Store store) {
        return "network " + BootState.netMode() + ", root " + BootState.knownRoot(context, store).report;
    }

    // The copied results.

    /** The results as text for the developer: one line per step, then the notes. */
    public static String text(Context context, Store store, Map<String, Result> results, Map<String, String> titles) {
        StringBuilder out = new StringBuilder();
        long started = startedAt(store);
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        out.append("DeviceChecker guided run ").append(ROUND);
        if (started != 0) out.append(", begun ").append(time.format(new Date(started)));
        out.append('\n').append("Android ").append(Shell.getprop("ro.build.display.id"))
                .append(" · ").append(Build.MODEL)
                .append(" · network ").append(BootState.netMode())
                .append(" · root ").append(BootState.knownRoot(context, store).report).append('\n');
        int number = 0;
        int open = 0;
        for (String id : steps()) {
            number++;
            Result result = results.get(id);
            boolean counted = done(store, result);
            if (!counted) open++;
            out.append(number).append(". ").append(counted ? result.status.report : "NOT DONE")
                    .append(' ').append(titles.get(id));
            if (counted) {
                out.append(": ").append(result.summary);
                Object note = result.metrics.get("note");
                if (note != null && !note.toString().isEmpty()) out.append(" — note: ").append(note);
            }
            out.append('\n');
        }
        if (open > 0) out.append(open).append(" step(s) not done\n");
        return out.toString();
    }
}

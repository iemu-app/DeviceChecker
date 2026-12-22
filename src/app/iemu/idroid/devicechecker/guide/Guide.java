// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

import android.content.Context;
import android.os.Build;

import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.util.Shell;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The guided run: what a device test still needs a person for, in order. A
 * computer runs everything else on a connected device (tools/device.py), so a
 * step belongs here only when it takes the person's hands, ears or judgement,
 * or the iPhone's own hardware. The run goes on from the first step without a
 * result since the guided run began, and at the end the person copies the
 * results as text.
 */
public final class Guide {
    /** The build this plan tests, in the copied results. */
    public static final String ROUND = "r107";

    private static final List<String> STEPS = Collections.unmodifiableList(Arrays.asList(
            "now_playing", "audio_control_center", "build_cards", "vibration", "build_cellular", "build_daily_use"));

    private Guide() {
    }

    /** The step ids in order. */
    public static List<String> steps() {
        return STEPS;
    }

    public static boolean isStep(String id) {
        return STEPS.contains(id);
    }

    // The run's state.

    /** When the guided run began; 0 before it did. */
    public static long startedAt(Store store) {
        JSONObject guide = store.object(Store.GUIDE);
        return guide == null || !ROUND.equals(guide.optString("round")) ? 0 : guide.optLong("started_at");
    }

    /** Begins a guided run (again): earlier results stop counting. */
    public static void begin(Store store) {
        try {
            store.putObject(Store.GUIDE, new JSONObject().put("round", ROUND).put("started_at", System.currentTimeMillis()));
        } catch (JSONException ignored) {
            // A run without a start: every result counts as before.
        }
    }

    /** Whether a step's result belongs to this guided run. */
    public static boolean done(Store store, Result result) {
        long started = startedAt(store);
        return started != 0 && result != null && result.finishedAt >= started;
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
                .append(" · network ").append(netMode()).append('\n');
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

    /** host, tproxy or null; an unset or unreadable property is host, iDroid's default. */
    private static String netMode() {
        String mode = Shell.getprop("ro.boot.kernarium.net_mode");
        return mode.isEmpty() || mode.startsWith("(") ? "host" : mode;
    }
}

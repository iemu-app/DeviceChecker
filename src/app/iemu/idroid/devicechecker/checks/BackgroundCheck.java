// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.Session;
import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Shell;
import app.iemu.idroid.devicechecker.util.SystemSettings;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Surviving the background: the person spends at least five minutes in
 * another iOS app. Afterwards the same guest must still be running (the same
 * boot id) and so must this app's process. The starting point is saved, so
 * if the process died the next launch still reports what happened.
 */
public final class BackgroundCheck extends Check {
    public static final String ID = "background";
    private static final long AWAY_MS = 5 * 60_000;

    public BackgroundCheck() {
        super(ID, Section.NETWORK, R.string.check_background, R.string.check_background_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Store store = Session.get(context).store();
        JSONObject before = snapshot(context);
        store.putObject(Store.BACKGROUND, before);
        long returnsBefore = reporter.returns();
        try {
            CharSequence hint = null;
            while (true) {
                Answer answer = reporter.ask(Prompt.action(context.getString(R.string.background_prompt), R.string.answer_back)
                        .hint(hint).build());
                if (answer == Answer.SKIP) return Result.builder().skip("Skipped by the person");
                long away = System.currentTimeMillis() - before.getLong("wall");
                if (away >= AWAY_MS) break;
                hint = context.getString(R.string.background_too_soon, Fmt.duration(away));
            }
            JSONObject after = snapshot(context);
            Result.Builder b = compare(before, after);
            b.metric("process_survived", true).metric("returns_seen", reporter.returns() - returnsBefore)
                    .metric("longest_guest_pause_s", reporter.longestPauseMs() / 1000);
            b.line("A pause is a jump in the guest's clocks between two ticks half a second apart: iOS suspended the guest.");
            boolean sameBoot = sameBoot(before, after);
            long wallS = (after.getLong("wall") - before.getLong("wall")) / 1000;
            b.key(Fmt.duration(wallS * 1000) + " away · same boot " + Fmt.yesNo(sameBoot));
            if (!sameBoot) return b.fail("The guest restarted while the person was away");
            return b.pass("After " + Fmt.duration(wallS * 1000) + " away, the guest and DeviceChecker's process were still running"
                    + "; the guest paused for up to " + reporter.longestPauseMs() / 1000 + " s");
        } finally {
            store.putObject(Store.BACKGROUND, null);
        }
    }

    /** The result when the process ended during the check: found by the next process. */
    public static Result leftover(Context context, JSONObject before) {
        try {
            JSONObject after = snapshot(context);
            Result.Builder b = compare(before, after);
            b.metric("process_survived", false);
            b.line("DeviceChecker's process ended while the person was away; this result was written by the next launch.");
            if (!sameBoot(before, after)) return b.fail("The guest restarted while the person was away");
            return b.fail("The guest kept running, but DeviceChecker's process was ended while the person was away");
        } catch (JSONException e) {
            return Result.builder().fail("The background check's saved state is unreadable: " + e.getMessage());
        }
    }

    private static JSONObject snapshot(Context context) throws JSONException {
        String bootId = Shell.read("/proc/sys/kernel/random/boot_id", 64);
        return new JSONObject()
                .put("pid", Process.myPid())
                .put("process_start_elapsed", Process.getStartElapsedRealtime())
                .put("wall", System.currentTimeMillis())
                .put("elapsed", SystemClock.elapsedRealtime())
                .put("uptime", SystemClock.uptimeMillis())
                .put("boot_id", bootId == null ? "" : bootId.trim())
                .put("boot_count", SystemSettings.globalInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1));
    }

    private static boolean sameBoot(JSONObject before, JSONObject after) {
        String a = before.optString("boot_id");
        String b = after.optString("boot_id");
        if (!a.isEmpty() && !b.isEmpty()) return a.equals(b);
        // Without a readable boot id: the boot count and a clock that did not go back.
        return before.optInt("boot_count") == after.optInt("boot_count") && after.optLong("elapsed") >= before.optLong("elapsed");
    }

    private static Result.Builder compare(JSONObject before, JSONObject after) throws JSONException {
        Result.Builder b = Result.builder();
        long wall = after.getLong("wall") - before.getLong("wall");
        long elapsed = after.getLong("elapsed") - before.getLong("elapsed");
        long uptime = after.getLong("uptime") - before.getLong("uptime");
        b.metric("away_wall_s", wall / 1000).metric("elapsed_realtime_advance_s", elapsed / 1000)
                .metric("uptime_advance_s", uptime / 1000)
                .metric("elapsed_continuous", elapsed >= 0)
                .metric("boot_id_same", before.optString("boot_id").equals(after.optString("boot_id")))
                .metric("boot_id_readable", !before.optString("boot_id").isEmpty())
                .metric("boot_count_before", before.optInt("boot_count")).metric("boot_count_after", after.optInt("boot_count"))
                .metric("pid_before", before.optInt("pid")).metric("pid_after", after.optInt("pid"));
        b.line("elapsedRealtime advanced %d s of the %d s of wall-clock time away.", elapsed / 1000, wall / 1000);
        return b;
    }
}

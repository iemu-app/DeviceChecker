// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;

/**
 * Turning the device: the guest's display follows the iOS view, so turning
 * the iPhone changes the display's rotation or swaps its width and height.
 * Either counts, as long as Android sees the new orientation.
 */
public final class RotationCheck extends Check {
    private static final long TIMEOUT_MS = 90_000;

    public RotationCheck() {
        super("rotation", Section.GRAPHICS, R.string.check_rotation, R.string.check_rotation_desc, Kind.INTERACTIVE);
    }

    /** What Android shows the app about its orientation at one moment. */
    private static final class Snapshot {
        int rotation;
        int width;
        int height;
        int orientation;

        boolean landscape() {
            return width > height;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "rotation %d°, window %dx%d, %s", rotation * 90, width, height,
                    orientation == Configuration.ORIENTATION_LANDSCAPE ? "landscape"
                            : orientation == Configuration.ORIENTATION_PORTRAIT ? "portrait" : "undefined");
        }
    }

    private static Snapshot snapshot(Reporter reporter) throws Exception {
        return reporter.onScreen(new ScreenTask<Snapshot>() {
            @Override
            public Snapshot run(Activity activity) {
                Snapshot s = new Snapshot();
                s.rotation = activity.getDisplay().getRotation();
                Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
                s.width = bounds.width();
                s.height = bounds.height();
                s.orientation = activity.getResources().getConfiguration().orientation;
                return s;
            }
        });
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Snapshot before = snapshot(reporter);
        b.metric("before", before.toString());
        PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(R.string.rotation_prompt))
                .no(R.string.answer_no_rotation).build());
        long start = SystemClock.elapsedRealtime();
        Snapshot after = null;
        Answer answer = null;
        try {
            while (SystemClock.elapsedRealtime() - start < TIMEOUT_MS) {
                answer = prompt.await(250);
                if (answer != null) break;
                Snapshot now = snapshot(reporter);
                prompt.setLive(now.toString());
                if (now.landscape() != before.landscape() || now.rotation != before.rotation
                        || now.orientation != before.orientation) {
                    // Let the layout settle, then record where it ended up.
                    reporter.sleep(800);
                    after = snapshot(reporter);
                    break;
                }
            }
        } finally {
            prompt.complete(Answer.EVENT);
        }
        if (after != null) {
            b.metric("after", after.toString()).metric("seconds", (SystemClock.elapsedRealtime() - start) / 1000);
            b.key(before.rotation * 90 + "° → " + after.rotation * 90 + "°");
            return b.pass("Android followed the rotation: " + before + " → " + after);
        }
        if (answer == Answer.SKIP) return b.skip("Skipped by the person");
        b.line("If iOS's Portrait Orientation Lock is on, the device does not rotate the app.");
        if (answer == Answer.NO) return b.fail("The person says the screen does not rotate; Android saw no change");
        return b.fail("Android saw no rotation within " + TIMEOUT_MS / 1000 + " s");
    }
}

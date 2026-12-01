// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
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
import app.iemu.idroid.devicechecker.core.Section;

/**
 * Video that iOS shows itself: on iDroid's iOS host the composer leaves a
 * decoded video layer to iOS, which shows the decoder's own picture under the
 * Android frame (docs/pip.md in the lineage repository), so only a person can
 * tell that what shows is the video, the right way up and in its frame. The
 * sample plays upright, then turned a quarter turn clockwise by the decoder's
 * rotation, and the person compares each with what the prompt describes.
 */
public final class VideoLayerCheck extends Check {
    private static final String ASSET = "h264.mp4";
    /** How long one answer may take before the check gives up. */
    private static final long WAIT_MS = 120_000;

    public VideoLayerCheck() {
        super("video_layer", Section.GRAPHICS, R.string.check_video_layer, R.string.check_video_layer_desc,
                Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        int[] rotations = {0, 90};
        int[] questions = {R.string.video_layer_upright, R.string.video_layer_turned};
        String[] names = {"upright", "turned"};
        for (int index = 0; index < rotations.length; ++index) {
            Answer answer;
            int shown;
            try (SurfacePlayer player = new SurfacePlayer(context, ASSET)) {
                String failure = player.start(reporter, rotations[index]);
                if (failure != null) return b.fail(failure);
                if (index == 0) b.metric("codec", player.codecName());
                PromptHandle prompt = reporter.show(Prompt.question(context.getString(questions[index])).build());
                long end = SystemClock.uptimeMillis() + WAIT_MS;
                while (prompt.answer() == null && !signal.isCanceled() && SystemClock.uptimeMillis() < end)
                    player.step();
                answer = prompt.answer();
                if (answer == null) prompt.complete(Answer.SKIP);
                shown = player.shown();
            }
            if (answer == null || answer == Answer.SKIP) return b.skip("Skipped by the person");
            b.metric(names[index] + "_shown_frames", shown);
            if (shown == 0) return b.fail("No frame reached the display " + names[index]);
            b.metric(names[index], answer == Answer.YES ? "yes" : "no");
            if (answer != Answer.YES)
                return b.fail("The person did not see the video " + names[index] + " in its frame");
        }
        return b.pass("The person saw the video upright and turned, each in its frame");
    }
}

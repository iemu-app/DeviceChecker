// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

/**
 * Video the way players show it: the H.264 sample decoded straight to a
 * SurfaceView, released at its presentation times and looped for a few
 * seconds, counting the frames the display actually showed. This is the path
 * a video layer takes to the composer (and to the iOS host's own video layer,
 * docs/pip.md in the lineage repository), unlike the ByteBuffer decode checks.
 */
public final class VideoPlaybackCheck extends Check {
    private static final String ASSET = "h264.mp4";
    private static final long PLAY_MS = 6000;

    public VideoPlaybackCheck() {
        super("video_playback", Section.GRAPHICS, R.string.check_video_playback,
                R.string.check_video_playback_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, final Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.video_playback_progress));
        Result.Builder b = Result.builder();
        try (SurfacePlayer player = new SurfacePlayer(context, ASSET)) {
            String failure = player.start(reporter, 0);
            if (player.codecName() != null) b.metric("codec", player.codecName());
            if (failure != null) return b.fail(failure);
            long end = System.nanoTime() + PLAY_MS * 1_000_000L;
            while (System.nanoTime() < end && !signal.isCanceled()) player.step();
            // Let the last released frames reach the display before counting.
            reporter.sleep(300);
            double seconds = player.startNs() < 0 ? 0 : (System.nanoTime() - player.startNs()) / 1e9;
            int shown = player.shown();
            int decoded = player.decoded();
            double fps = PLAY_MS > 0 ? shown * 1000.0 / PLAY_MS : 0;
            b.metric("decoded_frames", decoded).metric("shown_frames", shown).metric("late_frames", player.late())
                    .metric("shown_fps", Fmt.f1(fps)).metric("size", player.width() + "x" + player.height())
                    .metric("played_s", Fmt.f1(Math.min(seconds, PLAY_MS / 1000.0)));
            b.key(Fmt.f0(fps) + " fps");
            String summary = shown + " of " + decoded + " decoded frames shown in " + PLAY_MS / 1000 + " s ("
                    + Fmt.f1(fps) + " fps, " + player.late() + " late) by " + player.codecName();
            if (shown == 0) return b.fail("No frame reached the display: " + summary);
            if (fps < 24 || shown < decoded * 9 / 10) return b.warn(summary);
            return b.pass(summary);
        }
    }
}

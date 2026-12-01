// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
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
import app.iemu.idroid.devicechecker.util.Fmt;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Picture in picture out of the foreground: the H.264 sample plays to a
 * SurfaceView under a playing media session, and the person goes to the
 * iPhone's home screen, where iDroid moves the video into a floating window
 * and keeps the guest running with its display held. The guest's processes
 * stop drawing meanwhile (sys.idroid.drawing is false), which tells the check
 * when the hold began and ended; the video's frames must keep reaching the
 * display throughout, and the person says whether the window showed them.
 */
public final class PictureInPictureCheck extends Check {
    private static final String ASSET = "h264.mp4";
    private static final long WAIT_MS = 180_000;
    private static final String DRAWING = "sys.idroid.drawing";

    public PictureInPictureCheck() {
        super("picture_in_picture", Section.IOS, R.string.check_picture_in_picture,
                R.string.check_picture_in_picture_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        MediaSession session = new MediaSession(context, "DeviceChecker");
        long heldStart = 0;
        long heldEnd = 0;
        int framesAtStart = 0;
        int framesAtEnd = 0;
        Answer answer;
        try (SurfacePlayer player = new SurfacePlayer(context, ASSET)) {
            String failure = player.start(reporter, 0);
            if (failure != null) return b.fail(failure);
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, context.getString(R.string.picture_in_picture_title))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "DeviceChecker").build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f, SystemClock.elapsedRealtime()).build());
            session.setActive(true);
            PromptHandle prompt = reporter.show(
                    Prompt.waiting(context.getString(R.string.picture_in_picture_prompt)).build());
            long end = SystemClock.uptimeMillis() + WAIT_MS;
            long nextRead = 0;
            while (prompt.answer() == null && !signal.isCanceled() && SystemClock.uptimeMillis() < end) {
                player.step();
                long now = SystemClock.uptimeMillis();
                if (now < nextRead) continue;
                nextRead = now + 250;
                String value = property(DRAWING);
                boolean drawing = !"false".equals(value) && !"0".equals(value);
                if (!drawing && heldStart == 0) {
                    heldStart = now;
                    framesAtStart = player.shown();
                } else if (drawing && heldStart != 0) {
                    heldEnd = now;
                    framesAtEnd = player.shown();
                    prompt.complete(Answer.EVENT);
                }
            }
            answer = prompt.answer();
            if (answer == null) prompt.complete(Answer.SKIP);
        } finally {
            session.release();
        }
        if (answer == Answer.SKIP || (answer == null && signal.isCanceled())) return b.skip("Skipped by the person");
        if (heldStart == 0) return b.fail("The display was never held: picture in picture did not start");
        if (heldEnd == 0) return b.fail("The display was still held after " + WAIT_MS / 1000 + " s");
        double seconds = (heldEnd - heldStart) / 1000.0;
        int frames = framesAtEnd - framesAtStart;
        double fps = seconds > 0 ? frames / seconds : 0;
        b.metric("held_s", Fmt.f1(seconds)).metric("held_frames", frames).metric("held_fps", Fmt.f1(fps));
        b.key(Fmt.f0(fps) + " fps held");
        Answer shown = reporter.ask(Prompt.question(context.getString(R.string.picture_in_picture_question)).build());
        if (shown == Answer.SKIP || shown == null) return b.skip("Skipped by the person");
        b.metric("shown", shown == Answer.YES ? "yes" : "no");
        String summary = frames + " frames in " + Fmt.f1(seconds) + " s held (" + Fmt.f1(fps) + " fps)";
        if (seconds < 3) return b.fail("The display was held only " + Fmt.f1(seconds) + " s: " + summary);
        if (fps < 20) return b.fail("The video slowed while the display was held: " + summary);
        if (shown != Answer.YES) return b.fail("The window did not show the video: " + summary);
        return b.pass("The video kept playing in picture in picture: " + summary);
    }

    /** A system property, read with getprop as an application may. */
    private static String property(String name) {
        try {
            Process process = new ProcessBuilder("/system/bin/getprop", name).redirectErrorStream(true).start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                process.waitFor();
                return line == null ? "" : line.trim();
            }
        } catch (Exception e) {
            return "";
        }
    }
}

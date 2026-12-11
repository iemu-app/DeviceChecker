// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.opengl.GLES30;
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
import app.iemu.idroid.devicechecker.util.Egl;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Picture in Picture of Android's whole display out of the foreground: the
 * H.264 sample plays to a SurfaceView under a playing media session, first
 * without sound and then with a tone, and each time the person goes to the
 * iPhone's home screen for at least two minutes. iDroid shows Android's whole
 * display in a floating window meanwhile and keeps the guest running, its GPU
 * released for the window; sys.idroid.mirror says when the window's copy was
 * all the host showed, which times each stay.
 *
 * Throughout a stay the sample's frames must keep reaching the display, which
 * SurfaceFlinger composes on the GPU then, and a GL context of the check must
 * keep finishing its work: both stop if iOS takes the GPU from a window it
 * shows. A guest the host paused would leave a gap in the check's own loop.
 * The person says whether the window kept moving.
 */
public final class PictureInPictureCheck extends Check {
    private static final String ASSET = "h264.mp4";
    /** How long a stay must last. */
    private static final long STAY_MS = 120_000;
    /** How long the person has to leave, stay and come back. */
    private static final long WAIT_MS = 300_000;
    private static final String MIRROR = "sys.idroid.mirror";
    /** The longest the frames may stand still, or the loop pause, in a stay. */
    private static final long STALL_MS = 5_000;
    /** The longest one GL probe may take. */
    private static final long PROBE_MS = 2_000;

    public PictureInPictureCheck() {
        super("picture_in_picture", Section.IOS, R.string.check_picture_in_picture,
                R.string.check_picture_in_picture_desc, Kind.INTERACTIVE);
    }

    /** What one stay measured. */
    private static final class Stay {
        long startMs;
        long endMs;
        int framesAtStart;
        int framesAtEnd;
        /** The longest the frames stood still, and the loop paused. */
        long frameStallMs;
        long loopGapMs;
        int probes;
        long slowestProbeMs;
        String probeFailure;
        Answer answer;

        double seconds() {
            return (endMs - startMs) / 1000.0;
        }

        double fps() {
            double seconds = seconds();
            return seconds > 0 ? (framesAtEnd - framesAtStart) / seconds : 0;
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Result[] ended = new Result[1];
        Stay silent = stay(context, reporter, signal, false, b, ended);
        if (silent == null) return ended[0];
        Stay sound = stay(context, reporter, signal, true, b, ended);
        if (sound == null) return ended[0];
        Answer shown = reporter.ask(Prompt.question(context.getString(R.string.picture_in_picture_question)).build());
        if (shown == Answer.SKIP || shown == null) return b.skip("Skipped by the person");
        b.metric("shown", shown == Answer.YES ? "yes" : "no");
        String summary = describe("silent", silent) + "; " + describe("with sound", sound);
        b.key(Fmt.f0(silent.fps()) + " / " + Fmt.f0(sound.fps()) + " fps in the window");
        String failure = failure(silent);
        if (failure == null) failure = failure(sound);
        if (failure != null) return b.fail(failure + ": " + summary);
        if (shown != Answer.YES) return b.fail("The window did not keep showing Android: " + summary);
        return b.pass("Android kept running and drawing in the window: " + summary);
    }

    /**
     * One stay: plays the sample (with a tone when `withSound`) under a playing
     * session until the person has left for the window and come back. Returns
     * null when the check ends here, with its result in `ended[0]`.
     */
    private Stay stay(Context context, Reporter reporter, CancellationSignal signal, boolean withSound,
                      Result.Builder b, Result[] ended) throws Exception {
        Stay stay = new Stay();
        String phase = withSound ? "sound" : "silent";
        MediaSession session = new MediaSession(context, "DeviceChecker");
        AudioTrack tone = withSound ? NowPlayingCheck.tone() : null;
        GpuProbe probe = new GpuProbe();
        try (SurfacePlayer player = new SurfacePlayer(context, ASSET)) {
            String failure = player.start(reporter, 0);
            if (failure != null) {
                ended[0] = b.fail(failure);
                return null;
            }
            b.metric(phase + "_decoder", player.codecName());
            // The state comes before the activation, so that whoever lists the
            // active sessions finds it playing.
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, context.getString(R.string.picture_in_picture_title))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "DeviceChecker").build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f, SystemClock.elapsedRealtime()).build());
            session.setActive(true);
            if (tone != null) tone.play();
            probe.start();
            PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(
                    withSound ? R.string.picture_in_picture_prompt_sound : R.string.picture_in_picture_prompt))
                    .build());
            long end = SystemClock.uptimeMillis() + WAIT_MS;
            long nextRead = 0;
            long lastLoop = SystemClock.uptimeMillis();
            long lastFrameAt = lastLoop;
            int lastFrames = player.shown();
            while (prompt.answer() == null && !signal.isCanceled() && SystemClock.uptimeMillis() < end) {
                player.step();
                long now = SystemClock.uptimeMillis();
                int frames = player.shown();
                if (frames != lastFrames) {
                    lastFrames = frames;
                    lastFrameAt = now;
                }
                boolean inStay = stay.startMs != 0 && stay.endMs == 0;
                if (inStay) {
                    stay.loopGapMs = Math.max(stay.loopGapMs, now - lastLoop);
                    stay.frameStallMs = Math.max(stay.frameStallMs, now - lastFrameAt);
                }
                lastLoop = now;
                if (now < nextRead) continue;
                nextRead = now + 250;
                boolean mirrored = "1".equals(property(MIRROR));
                if (mirrored && stay.startMs == 0) {
                    stay.startMs = now;
                    stay.framesAtStart = frames;
                    lastFrameAt = now;
                    probe.reset();
                } else if (!mirrored && inStay) {
                    stay.endMs = now;
                    stay.framesAtEnd = frames;
                    prompt.complete(Answer.EVENT);
                } else if (inStay) {
                    prompt.setLive(context.getString(R.string.picture_in_picture_live,
                            (now - stay.startMs) / 1000, frames - stay.framesAtStart));
                }
            }
            stay.answer = prompt.answer();
            if (stay.answer == null) prompt.complete(Answer.SKIP);
        } finally {
            probe.stop();
            if (tone != null) {
                tone.stop();
                tone.release();
            }
            session.release();
        }
        stay.probes = probe.count();
        stay.slowestProbeMs = probe.slowestMs();
        stay.probeFailure = probe.failure();
        if (stay.answer == Answer.SKIP || (stay.answer == null && signal.isCanceled())) {
            ended[0] = b.skip("Skipped by the person");
            return null;
        }
        if (stay.startMs == 0) {
            ended[0] = b.fail("The window's copy of the display never began (" + phase + "): iDroid did not keep Android running");
            return null;
        }
        if (stay.endMs == 0) {
            ended[0] = b.fail("iDroid had not come back after " + WAIT_MS / 1000 + " s (" + phase + ")");
            return null;
        }
        b.metric(phase + "_s", Fmt.f1(stay.seconds())).metric(phase + "_fps", Fmt.f1(stay.fps()))
                .metric(phase + "_frame_stall_ms", stay.frameStallMs).metric(phase + "_loop_gap_ms", stay.loopGapMs)
                .metric(phase + "_gl_probes", stay.probes).metric(phase + "_gl_slowest_ms", stay.slowestProbeMs);
        return stay;
    }

    private static String failure(Stay stay) {
        if (stay.seconds() * 1000 < STAY_MS) return "The stay lasted only " + Fmt.f1(stay.seconds()) + " s";
        if (stay.loopGapMs > STALL_MS) return "Android stopped for " + stay.loopGapMs + " ms in the window";
        if (stay.frameStallMs > STALL_MS) return "The video stood still for " + stay.frameStallMs + " ms";
        if (stay.probeFailure != null) return "The GPU failed in the window: " + stay.probeFailure;
        if (stay.slowestProbeMs > PROBE_MS) return "The GPU took " + stay.slowestProbeMs + " ms to draw";
        if (stay.fps() < 20) return "The video slowed in the window";
        return null;
    }

    private static String describe(String phase, Stay stay) {
        return phase + " " + Fmt.f1(stay.seconds()) + " s, " + Fmt.f1(stay.fps()) + " fps, GL "
                + stay.probes + " draws (slowest " + stay.slowestProbeMs + " ms)";
    }

    /**
     * Draws into a pbuffer of its own once a second and waits for the GPU to
     * finish, on a thread of its own, counting the draws since the last reset
     * and the slowest of them.
     */
    private static final class GpuProbe {
        private Thread mThread;
        private volatile boolean mRunning;
        private int mCount;
        private long mSlowestMs;
        private String mFailure;

        void start() {
            mRunning = true;
            mThread = new Thread(this::run, "picture-in-picture-gl");
            mThread.start();
        }

        synchronized void reset() {
            mCount = 0;
            mSlowestMs = 0;
        }

        synchronized int count() {
            return mCount;
        }

        synchronized long slowestMs() {
            return mSlowestMs;
        }

        synchronized String failure() {
            return mFailure;
        }

        void stop() throws InterruptedException {
            mRunning = false;
            if (mThread != null) mThread.join(PROBE_MS * 3);
        }

        private void run() {
            try (Egl egl = new Egl(false, false)) {
                egl.pbuffer(256, 256);
                int frame = 0;
                while (mRunning) {
                    long start = SystemClock.uptimeMillis();
                    GLES30.glClearColor((frame++ % 2), 0.5f, 0.25f, 1f);
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
                    GLES30.glFinish();
                    int error = GLES30.glGetError();
                    long took = SystemClock.uptimeMillis() - start;
                    synchronized (this) {
                        mCount++;
                        mSlowestMs = Math.max(mSlowestMs, took);
                        if (error != GLES30.GL_NO_ERROR && mFailure == null) mFailure = "GL error " + error;
                    }
                    SystemClock.sleep(1000);
                }
            } catch (RuntimeException e) {
                synchronized (this) {
                    if (mFailure == null) mFailure = e.getMessage();
                }
            }
        }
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

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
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
 * A media session on the iPhone's Now Playing: a soft tone plays under a
 * session with a title and a picture, which iDroid shows in Control Center
 * and on the lock screen, and the person pauses and plays it from there.
 * Each step passes when the session takes the control.
 */
public final class NowPlayingCheck extends Check {
    private static final long WAIT_MS = 120_000;
    private static final int RATE = 48000;
    /** How long the session stays without a playback state after it is activated. */
    static final long ACTIVATE_DELAY_MS = 2000;

    public NowPlayingCheck() {
        super("now_playing", Section.IOS, R.string.check_now_playing, R.string.check_now_playing_desc,
                Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        HandlerThread thread = new HandlerThread("now-playing");
        thread.start();
        MediaSession session = new MediaSession(context, "DeviceChecker");
        AudioTrack track = tone();
        final PromptHandle[] waiting = new PromptHandle[1];
        final String[] expected = new String[1];
        try {
            final long[] position = {0};
            final long[] since = {SystemClock.elapsedRealtime()};
            final boolean[] playing = {true};
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    changed(true, "play");
                }

                @Override
                public void onPause() {
                    changed(false, "pause");
                }

                private void changed(boolean play, String control) {
                    long now = SystemClock.elapsedRealtime();
                    if (playing[0]) position[0] += now - since[0];
                    since[0] = now;
                    playing[0] = play;
                    if (play) track.play();
                    else track.pause();
                    state(session, play, position[0], since[0]);
                    PromptHandle prompt = waiting[0];
                    if (prompt != null && control.equals(expected[0])) prompt.complete(Answer.EVENT);
                }
            }, new Handler(thread.getLooper()));
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, context.getString(R.string.now_playing_title))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "DeviceChecker")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 600_000)
                    .putBitmap(MediaMetadata.METADATA_KEY_ART, artwork()).build());
            // As Media3 does: active while it has no playback state, then
            // buffering, then playing. iDroid must follow it all the way.
            session.setActive(true);
            reporter.sleep(ACTIVATE_DELAY_MS);
            state(session, PlaybackState.STATE_BUFFERING, 0, SystemClock.elapsedRealtime());
            reporter.sleep(1000);
            since[0] = SystemClock.elapsedRealtime();
            track.play();
            state(session, true, 0, since[0]);

            String[] controls = {"pause", "play"};
            int[] texts = {R.string.now_playing_pause, R.string.now_playing_play};
            for (int index = 0; index < controls.length; ++index) {
                expected[0] = controls[index];
                PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(texts[index])).build());
                waiting[0] = prompt;
                long end = SystemClock.uptimeMillis() + WAIT_MS;
                while (prompt.answer() == null && !signal.isCanceled() && SystemClock.uptimeMillis() < end)
                    reporter.sleep(200);
                Answer answer = prompt.answer();
                waiting[0] = null;
                if (answer == null) {
                    prompt.complete(Answer.SKIP);
                    if (signal.isCanceled()) return b.skip("Skipped by the person");
                    return b.fail("The session did not take " + controls[index] + " from the iPhone within "
                            + WAIT_MS / 1000 + " s");
                }
                if (answer != Answer.EVENT) return b.skip("Skipped by the person");
                b.metric(controls[index], "taken");
            }
            Answer shown = reporter.ask(Prompt.question(context.getString(R.string.now_playing_shown)).build());
            if (shown == Answer.SKIP || shown == null) return b.skip("Skipped by the person");
            b.metric("shown", shown == Answer.YES ? "yes" : "no");
            if (shown != Answer.YES) return b.fail("The session took the controls, but Now Playing did not show it right");
            return b.pass("Now Playing showed the session, and its pause and play reached it");
        } finally {
            // No control reaches a released track: the session's thread ends first.
            session.release();
            thread.quit();
            thread.join(1000);
            track.release();
        }
    }

    private static void state(MediaSession session, boolean playing, long position, long since) {
        state(session, playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position, since);
    }

    static void state(MediaSession session, int state, long position, long since) {
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_STOP)
                .setState(state, position, state == PlaybackState.STATE_PLAYING ? 1f : 0f, since).build());
    }

    /** A second of a soft 440 Hz tone, looped. */
    static AudioTrack tone() {
        short[] samples = new short[RATE];
        for (int i = 0; i < samples.length; ++i)
            samples[i] = (short) (Math.sin(2 * Math.PI * 440 * i / RATE) * 1200);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.length * 2).build();
        track.write(samples, 0, samples.length);
        track.setLoopPoints(0, samples.length, -1);
        return track;
    }

    /** The video sample's colors: a blue square with a yellow box near its top left. */
    static Bitmap artwork() {
        Bitmap art = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(art);
        canvas.drawColor(Color.rgb(0x2D, 0x5F, 0xA0));
        Paint paint = new Paint();
        paint.setColor(Color.rgb(0xF2, 0xC1, 0x4E));
        canvas.drawRect(40, 40, 140, 100, paint);
        return art;
    }
}

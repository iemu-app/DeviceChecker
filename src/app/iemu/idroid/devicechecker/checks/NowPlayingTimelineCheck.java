// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;

/**
 * The player of the host's Now Playing regression test (`NowPlayingGuestTests`),
 * started by name only (`--es run now_playing_timeline`): a media session the
 * way Media3 drives one. It is active with no playback state for 2 s, then
 * buffers for 1 s, then plays "iDroid test tone" (60 s, with artwork), and
 * takes the controls the host sends: pause, play, seek, next (a second item,
 * "iDroid test tone 2") and stop, which ends the check. Every control is logged
 * (tag DeviceChecker, `CONTROL <name>`).
 */
public final class NowPlayingTimelineCheck extends Check {
    private static final long TIMEOUT_MS = 15 * 60_000;
    private static final long DURATION_MS = 60_000;

    public NowPlayingTimelineCheck() {
        super("now_playing_timeline", Section.IOS, R.string.check_now_playing_timeline,
                R.string.check_now_playing_timeline_desc, Kind.AUTOMATIC);
    }

    @Override
    public boolean inBatch() {
        return false;
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        HandlerThread thread = new HandlerThread("now-playing-timeline");
        thread.start();
        MediaSession session = new MediaSession(context, "DeviceChecker");
        AudioTrack track = NowPlayingCheck.tone();
        final Object lock = new Object();
        // Guarded by lock, written on the session's thread.
        final long[] position = {0};
        final long[] since = {0};
        final int[] state = {PlaybackState.STATE_NONE};
        final boolean[] stopped = {false};
        try {
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    move("play", PlaybackState.STATE_PLAYING, -1);
                }

                @Override
                public void onPause() {
                    move("pause", PlaybackState.STATE_PAUSED, -1);
                }

                @Override
                public void onSeekTo(long to) {
                    move("seek " + to, state[0], to);
                }

                @Override
                public void onSkipToNext() {
                    metadata(session, context, 2);
                    move("next", PlaybackState.STATE_PLAYING, 0);
                }

                @Override
                public void onStop() {
                    move("stop", PlaybackState.STATE_STOPPED, -1);
                    synchronized (lock) {
                        stopped[0] = true;
                        lock.notifyAll();
                    }
                }

                /** Takes the new state; `to` is the new position, or -1 to keep going from here. */
                private void move(String control, int next, long to) {
                    Log.i("DeviceChecker", "CONTROL " + control);
                    synchronized (lock) {
                        long now = SystemClock.elapsedRealtime();
                        if (to >= 0) position[0] = to;
                        else if (state[0] == PlaybackState.STATE_PLAYING) position[0] += now - since[0];
                        since[0] = now;
                        state[0] = next;
                        if (next == PlaybackState.STATE_PLAYING) track.play();
                        else track.pause();
                        NowPlayingCheck.state(session, next, position[0], now);
                    }
                }
            }, new Handler(thread.getLooper()));
            metadata(session, context, 1);
            // Active while it has no playback state, as Media3 is.
            session.setActive(true);
            reporter.sleep(NowPlayingCheck.ACTIVATE_DELAY_MS);
            synchronized (lock) {
                state[0] = PlaybackState.STATE_BUFFERING;
                since[0] = SystemClock.elapsedRealtime();
                NowPlayingCheck.state(session, state[0], 0, since[0]);
            }
            reporter.sleep(1000);
            synchronized (lock) {
                state[0] = PlaybackState.STATE_PLAYING;
                since[0] = SystemClock.elapsedRealtime();
                track.play();
                NowPlayingCheck.state(session, state[0], 0, since[0]);
            }
            Log.i("DeviceChecker", "PLAYING");
            long end = SystemClock.uptimeMillis() + TIMEOUT_MS;
            while (!signal.isCanceled() && SystemClock.uptimeMillis() < end) {
                synchronized (lock) {
                    if (stopped[0]) return Result.builder().pass("The host sent stop");
                    lock.wait(200);
                }
            }
            return Result.builder().skip("No stop from the host");
        } finally {
            session.release();
            thread.quit();
            thread.join(1000);
            track.release();
        }
    }

    private static void metadata(MediaSession session, Context context, int item) {
        String title = context.getString(R.string.now_playing_title);
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, item == 1 ? title : title + " 2")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "DeviceChecker")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, DURATION_MS)
                .putBitmap(MediaMetadata.METADATA_KEY_ART, NowPlayingCheck.artwork()).build());
    }
}

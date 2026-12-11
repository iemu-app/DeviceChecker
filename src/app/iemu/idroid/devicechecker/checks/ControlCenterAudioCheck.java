// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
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

/**
 * Sound while iOS Control Center is open: a steady tone plays through
 * AudioTrack while the person pulls down Control Center for about 30 s, which
 * leaves iDroid Emu inactive but in front. The check counts the track's
 * underruns and the stalls of its playback position, which Android sees when
 * its output stream stops; a mute of the iPhone's output keeps Android's clock
 * running, so only the person hears it, and says so at the end.
 */
public final class ControlCenterAudioCheck extends Check {
    private static final int RATE = 48000;
    private static final int TONE_HZ = 440;
    private static final long BASELINE_MS = 3000;
    private static final long AWAY_MS = 25_000;
    /** The playback position stands still longer than this only when the output stream stops. */
    private static final long STALL_MS = 150;
    private static final long SAMPLE_MS = 5;

    public ControlCenterAudioCheck() {
        super("audio_control_center", Section.AUDIO, R.string.check_cc_audio, R.string.check_cc_audio_desc,
                Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        AudioManager audio = context.getSystemService(AudioManager.class);
        int volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        b.metric("media_volume", volume + "/" + audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.cc_audio_ready), R.string.answer_start)
                .hint(volume == 0 ? context.getString(R.string.cc_audio_volume_zero) : null).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");

        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, RATE / 5 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        Tone tone = new Tone(track);
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED) return b.fail("AudioTrack did not initialize");
            b.metric("buffer_frames", track.getBufferSizeInFrames());
            tone.fill();
            track.play();

            // A few seconds in front first: what the output does with nothing in the way.
            reporter.progress(context.getString(R.string.cc_audio_playing));
            Watch baseline = new Watch(track);
            long baselineEnd = SystemClock.uptimeMillis() + BASELINE_MS;
            while (SystemClock.uptimeMillis() < baselineEnd) {
                if (signal.isCanceled()) throw new OperationCanceledException();
                tone.fill();
                baseline.sample();
                reporter.sleep(SAMPLE_MS);
            }

            Watch away = new Watch(track);
            CharSequence hint = null;
            while (true) {
                PromptHandle prompt = reporter.show(Prompt.action(context.getString(R.string.cc_audio_prompt),
                        R.string.answer_back).hint(hint).build());
                long live = 0;
                while (prompt.answer() == null) {
                    if (signal.isCanceled()) {
                        prompt.complete(Answer.SKIP);
                        throw new OperationCanceledException();
                    }
                    tone.fill();
                    away.sample();
                    long now = SystemClock.uptimeMillis();
                    if (now - live >= 500) {
                        live = now;
                        prompt.setLive(context.getString(R.string.cc_audio_live, Fmt.duration(away.elapsedMs()),
                                away.underruns(), Fmt.duration(away.longestStallMs)));
                    }
                    reporter.sleep(SAMPLE_MS);
                }
                if (prompt.answer() != Answer.YES) return b.skip("Skipped by the person");
                if (away.elapsedMs() >= AWAY_MS) break;
                hint = context.getString(R.string.cc_audio_too_soon, Fmt.duration(away.elapsedMs()));
            }
            away.sample();
            tone.stop();

            b.metric("baseline_s", baseline.elapsedMs() / 1000.0)
                    .metric("baseline_underruns", baseline.underruns())
                    .metric("baseline_longest_stall_ms", baseline.longestStallMs)
                    .metric("control_center_s", away.elapsedMs() / 1000.0)
                    .metric("underruns", away.underruns())
                    .metric("longest_stall_ms", away.longestStallMs)
                    .metric("stalls_over_" + STALL_MS + "_ms", away.stalls)
                    .metric("frames_per_s", Math.round(away.framesPerSecond()))
                    .metric("total_underruns", track.getUnderrunCount());
            b.line("A mute of the iPhone's output keeps Android's clock running, so the person's answer is the only"
                    + " record of it; underruns and stalls of the playback position are what Android sees.");
            b.key(away.underruns() + " underruns · longest stall " + away.longestStallMs + " ms");

            Answer heard = reporter.ask(Prompt.question(context.getString(R.string.cc_audio_question)).build());
            if (heard != Answer.YES && heard != Answer.NO) return b.skip("Skipped by the person");
            b.metric("answer", heard == Answer.YES ? "no break" : "break heard");
            String seen = away.underruns() + " underruns, " + away.stalls + " stalls over " + STALL_MS
                    + " ms (longest " + away.longestStallMs + " ms) in " + Fmt.duration(away.elapsedMs());
            if (away.underruns() > 0 || away.stalls > 0) {
                return b.fail("Android's output broke while Control Center was open: " + seen
                        + (heard == Answer.NO ? "; the person heard a break" : ""));
            }
            if (heard == Answer.NO) {
                return b.fail("The person heard a break that Android did not see (" + seen
                        + "): the iPhone's output was muted or restarted");
            }
            return b.pass("The tone played on while Control Center was open: " + seen);
        } finally {
            tone.stop();
            track.release();
        }
    }

    /** A steady tone, written without blocking whenever the track has room, so the check's thread stays free. */
    private static final class Tone {
        private final AudioTrack mTrack;
        private final short[] mChunk = new short[RATE / 50];
        private double mPhase;
        private boolean mStopped;

        Tone(AudioTrack track) {
            mTrack = track;
        }

        void fill() {
            if (mStopped) return;
            while (true) {
                for (int i = 0; i < mChunk.length; i++) {
                    mChunk[i] = (short) (6000 * Math.sin(mPhase));
                    mPhase += 2 * Math.PI * TONE_HZ / RATE;
                }
                int written = mTrack.write(mChunk, 0, mChunk.length, AudioTrack.WRITE_NON_BLOCKING);
                if (written < 0) throw new IllegalStateException("AudioTrack.write returned " + written);
                if (written < mChunk.length) {
                    // The rest of the chunk is written next time, from where it stopped.
                    mPhase -= 2 * Math.PI * TONE_HZ / RATE * (mChunk.length - written);
                    return;
                }
                mPhase %= 2 * Math.PI;
            }
        }

        void stop() {
            if (mStopped) return;
            mStopped = true;
            if (mTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                mTrack.pause();
                mTrack.flush();
            }
        }
    }

    /**
     * The track's playback position over a span: how long it stood still at
     * most, how often longer than STALL_MS, and its underruns.
     */
    private static final class Watch {
        private final AudioTrack mTrack;
        private final long mStart = SystemClock.uptimeMillis();
        private final int mUnderrunsBefore;
        private final long mPositionBefore;
        private long mPosition;
        private long mLastMoved = mStart;
        private long mLast = mStart;
        long longestStallMs;
        int stalls;

        Watch(AudioTrack track) {
            mTrack = track;
            mUnderrunsBefore = track.getUnderrunCount();
            mPositionBefore = position();
            mPosition = mPositionBefore;
        }

        void sample() {
            long now = SystemClock.uptimeMillis();
            long position = position();
            long still = now - mLastMoved;
            if (position != mPosition) {
                if (still > STALL_MS) stalls++;
                mPosition = position;
                mLastMoved = now;
            }
            longestStallMs = Math.max(longestStallMs, still);
            mLast = now;
        }

        long elapsedMs() {
            return mLast - mStart;
        }

        int underruns() {
            return mTrack.getUnderrunCount() - mUnderrunsBefore;
        }

        double framesPerSecond() {
            long ms = elapsedMs();
            return ms <= 0 ? 0 : (mPosition - mPositionBefore) * 1000.0 / ms;
        }

        private long position() {
            return mTrack.getPlaybackHeadPosition() & 0xffffffffL;
        }
    }
}

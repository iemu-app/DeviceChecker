// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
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
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;

/**
 * Sound out: a one-second 440 Hz tone through AudioTrack, which on iDroid
 * plays through the device's audio output. The person says whether they
 * heard it; the track's underruns show whether the guest kept it fed.
 */
public final class SpeakerCheck extends Check {
    private static final int RATE = 48000;
    private static final int TONE_HZ = 440;

    public SpeakerCheck() {
        super("speaker", Section.AUDIO, R.string.check_speaker, R.string.check_speaker_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        AudioManager audio = context.getSystemService(AudioManager.class);
        int volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        b.metric("media_volume", volume + "/" + max);
        StringBuilder outputs = new StringBuilder();
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            outputs.append(outputs.length() == 0 ? "" : ", ").append(device.getProductName()).append(" (type ")
                    .append(device.getType()).append(')');
        }
        b.metric("outputs", outputs.toString());
        b.metric("native_output_rate", AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC));

        short[] tone = new short[RATE];
        int fade = RATE / 50;
        for (int i = 0; i < tone.length; i++) {
            double envelope = Math.min(1.0, Math.min(i, tone.length - 1 - i) / (double) fade);
            tone[i] = (short) (16000 * envelope * Math.sin(2 * Math.PI * TONE_HZ * i / RATE));
        }
        int plays = 0;
        int underruns = 0;
        Answer answer;
        do {
            reporter.progress(context.getString(R.string.speaker_playing));
            underruns += play(tone, b, signal);
            plays++;
            String hint = volume == 0 ? context.getString(R.string.speaker_volume_zero) : null;
            answer = reporter.ask(Prompt.question(context.getString(R.string.speaker_question)).hint(hint)
                    .again(R.string.answer_again).build());
        } while (answer == Answer.AGAIN && plays < 5);
        b.metric("plays", plays).metric("underruns", underruns);
        b.key(underruns + " underruns");
        return answered(answer, b, "The person heard the tone; " + underruns + " underruns",
                "The person did not hear the tone (media volume " + volume + "/" + max + ")");
    }

    /** Plays the tone in streaming mode and returns the track's underruns. */
    private static int play(short[] tone, Result.Builder b, CancellationSignal signal) throws InterruptedException {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, RATE / 5 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        try {
            b.metric("buffer_frames", track.getBufferSizeInFrames());
            track.play();
            for (int at = 0; at < tone.length; ) {
                if (signal.isCanceled()) throw new OperationCanceledException();
                int written = track.write(tone, at, Math.min(2048, tone.length - at), AudioTrack.WRITE_BLOCKING);
                if (written < 0) throw new IllegalStateException("AudioTrack.write returned " + written);
                at += written;
            }
            // Wait until the tone has played out, at most two more seconds.
            long deadline = SystemClock.elapsedRealtime() + 2000;
            while (track.getPlaybackHeadPosition() < tone.length && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(50);
            }
            b.metric("played_frames", track.getPlaybackHeadPosition());
            return track.getUnderrunCount();
        } finally {
            track.stop();
            track.release();
        }
    }
}

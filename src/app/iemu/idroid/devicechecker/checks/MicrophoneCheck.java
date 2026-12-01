// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.Manifest;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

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
 * Sound in: three seconds from the microphone while the person speaks. The
 * guest's microphone carries silence until the person turns Microphone on in
 * iDroid Emu, so all zeros means that switch, not a broken microphone.
 */
public final class MicrophoneCheck extends Check {
    private static final int RATE = 48000;
    private static final int SECONDS = 3;
    private static final double PASS_DBFS = -50;

    public MicrophoneCheck() {
        super("microphone", Section.AUDIO, R.string.check_microphone, R.string.check_microphone_desc, Kind.INTERACTIVE);
    }

    @Override
    public String[] permissions() {
        return new String[] {Manifest.permission.RECORD_AUDIO};
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.mic_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");

        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord record = new AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(Math.max(min * 2, RATE / 5 * 2))
                .build();
        PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(R.string.mic_recording)).build());
        try {
            if (record.getState() != AudioRecord.STATE_INITIALIZED) return b.fail("AudioRecord did not initialize");
            record.startRecording();
            short[] buffer = new short[RATE / 10];
            int skip = RATE / 5;
            long frames = 0;
            long counted = 0;
            long zeros = 0;
            double sum = 0;
            int peak = 0;
            double windowSum = 0;
            int windowCount = 0;
            while (frames < (long) RATE * SECONDS) {
                if (signal.isCanceled()) throw new OperationCanceledException();
                if (prompt.answer() == Answer.SKIP) return b.skip("Skipped by the person");
                int n = record.read(buffer, 0, buffer.length);
                if (n < 0) throw new IllegalStateException("AudioRecord.read returned " + n);
                for (int i = 0; i < n; i++, frames++) {
                    // The first 200 ms carry the stream's start, not the room.
                    if (frames < skip) continue;
                    int s = buffer[i];
                    sum += (double) s * s;
                    windowSum += (double) s * s;
                    windowCount++;
                    peak = Math.max(peak, Math.abs(s));
                    if (s == 0) zeros++;
                    counted++;
                }
                if (windowCount >= RATE / 5) {
                    long left = Math.max(0, ((long) RATE * SECONDS - frames) / RATE + 1);
                    prompt.setLive(context.getString(R.string.mic_live, left, Fmt.f0(dbfs(Math.sqrt(windowSum / windowCount)))));
                    windowSum = 0;
                    windowCount = 0;
                }
            }
            record.stop();
            AudioDeviceInfo device = record.getRoutedDevice();
            if (device != null) b.metric("device", device.getProductName() + " (type " + device.getType() + ")");
            double rms = counted > 0 ? Math.sqrt(sum / counted) : 0;
            double rmsDb = dbfs(rms);
            double peakDb = dbfs(peak);
            b.metric("rms_dbfs", rmsDb).metric("peak_dbfs", peakDb).metric("zero_samples_percent", 100.0 * zeros / Math.max(1, counted))
                    .metric("pass_above_dbfs", PASS_DBFS);
            b.key(Fmt.f0(rmsDb) + " dBFS");
            if (peak == 0) {
                return b.fail("Digital silence: turn on Microphone in iDroid Emu, then run the check again");
            }
            String summary = "RMS " + Fmt.f1(rmsDb) + " dBFS, peak " + Fmt.f1(peakDb) + " dBFS";
            return rmsDb > PASS_DBFS ? b.pass(summary) : b.fail(summary + ": too quiet (need above " + Fmt.f0(PASS_DBFS) + " dBFS)");
        } finally {
            prompt.complete(Answer.EVENT);
            record.release();
        }
    }

    private static double dbfs(double level) {
        return level <= 0 ? -120 : 20 * Math.log10(level / 32768.0);
    }
}

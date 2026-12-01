// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import android.util.Base64;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * AAC through MediaCodec, which on iDroid is iOS's AudioToolbox: one second
 * of a 1 kHz tone encoded, then decoded back both as raw access units and as
 * ADTS, and the tone measured again.
 */
public final class AacCheck extends Check {
    private static final String AAC = MediaFormat.MIMETYPE_AUDIO_AAC;
    private static final int RATE = 44100;
    private static final int CHANNELS = 2;
    private static final int TONE_HZ = 1000;
    private static final int AMPLITUDE = 8000;
    private static final long STEP_US = 1024L * 1_000_000 / RATE;

    public AacCheck() {
        super("aac", Section.GRAPHICS, R.string.check_aac, R.string.check_aac_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.aac_progress));
        Result.Builder b = Result.builder();
        MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        MediaFormat format = MediaFormat.createAudioFormat(AAC, RATE, CHANNELS);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
        String encoderName = list.findEncoderForFormat(format);
        if (encoderName == null) return b.fail("No AAC-LC encoder for 44.1 kHz stereo");
        b.metric("encoder", encoderName);

        // Pieces of 1024 frames: one AAC frame's worth of samples each.
        List<byte[]> pcm = new ArrayList<>();
        for (int start = 0; start < RATE; start += 1024) {
            int count = Math.min(1024, RATE - start);
            ByteBuffer piece = ByteBuffer.allocate(count * CHANNELS * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int frame = start; frame < start + count; frame++) {
                short value = (short) (AMPLITUDE * Math.sin(2 * Math.PI * TONE_HZ * frame / RATE));
                for (int c = 0; c < CHANNELS; c++) piece.putShort(value);
            }
            pcm.add(piece.array());
        }
        MediaCodec encoder = MediaCodec.createByCodecName(encoderName);
        byte[][] config = new byte[1][];
        List<byte[]> units;
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();
            units = pass(encoder, pcm, config, signal);
        } finally {
            encoder.release();
        }
        b.metric("access_units", units.size())
                .metric("codec_config", config[0] == null ? "none" : Base64.encodeToString(config[0], Base64.NO_WRAP));
        if (units.isEmpty() || config[0] == null) return b.fail(encoderName + " gave no access units or no configuration");

        MediaFormat raw = MediaFormat.createAudioFormat(AAC, RATE, CHANNELS);
        raw.setByteBuffer("csd-0", ByteBuffer.wrap(config[0]));
        String decoderName = list.findDecoderForFormat(raw);
        if (decoderName == null) return b.fail("No AAC decoder for 44.1 kHz stereo");
        b.metric("decoder", decoderName);
        double[] fromRaw = decode(decoderName, raw, units, signal);

        List<byte[]> adts = new ArrayList<>();
        for (byte[] unit : units) adts.add(adts(unit));
        MediaFormat adtsFormat = MediaFormat.createAudioFormat(AAC, RATE, CHANNELS);
        adtsFormat.setInteger(MediaFormat.KEY_IS_ADTS, 1);
        double[] fromAdts = decode(decoderName, adtsFormat, adts, signal);

        double expectedRms = AMPLITUDE / Math.sqrt(2);
        b.metric("raw_tone_hz", fromRaw[0]).metric("raw_rms", fromRaw[1])
                .metric("adts_tone_hz", fromAdts[0]).metric("adts_rms", fromAdts[1])
                .metric("expected_tone_hz", TONE_HZ).metric("expected_rms", expectedRms);
        b.key(Fmt.f0(fromRaw[0]) + " Hz back");
        boolean ok = near(fromRaw, expectedRms) && near(fromAdts, expectedRms);
        String summary = "1 kHz tone encoded by " + encoderName + " and decoded back at " + Fmt.f0(fromRaw[0])
                + " Hz (raw) and " + Fmt.f0(fromAdts[0]) + " Hz (ADTS)";
        return ok ? b.pass(summary) : b.fail(summary + "; expected about 1000 Hz at RMS " + Fmt.f0(expectedRms));
    }

    private static boolean near(double[] tone, double rms) {
        return Math.abs(tone[0] - TONE_HZ) <= 20 && tone[1] > rms * 0.5 && tone[1] < rms * 1.5;
    }

    /** {frequency, RMS} of the decoded samples. */
    private static double[] decode(String name, MediaFormat format, List<byte[]> units, CancellationSignal signal) throws Exception {
        MediaCodec decoder = MediaCodec.createByCodecName(name);
        try {
            decoder.configure(format, null, null, 0);
            decoder.start();
            List<byte[]> pcm = pass(decoder, units, null, signal);
            MediaFormat out = decoder.getOutputFormat();
            int channels = out.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? out.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : CHANNELS;
            return tone(pcm, channels);
        } finally {
            decoder.release();
        }
    }

    /** One pass of a codec, each input in its own buffer, then the end of stream. */
    private static List<byte[]> pass(MediaCodec codec, List<byte[]> inputs, byte[][] config, CancellationSignal signal) {
        List<byte[]> outputs = new ArrayList<>();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int next = 0;
        boolean sentEnd = false;
        long start = SystemClock.elapsedRealtime();
        while (true) {
            if (signal.isCanceled()) throw new OperationCanceledException();
            if (SystemClock.elapsedRealtime() - start > 20_000) throw new IllegalStateException(codec.getName() + " did not finish within 20 s");
            if (!sentEnd) {
                int in = codec.dequeueInputBuffer(5_000);
                if (in >= 0) {
                    if (next < inputs.size()) {
                        byte[] data = inputs.get(next);
                        codec.getInputBuffer(in).put(data);
                        codec.queueInputBuffer(in, 0, data.length, next * STEP_US, 0);
                        next++;
                    } else {
                        codec.queueInputBuffer(in, 0, 0, next * STEP_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        sentEnd = true;
                    }
                }
            }
            int out = codec.dequeueOutputBuffer(info, 5_000);
            if (out >= 0) {
                ByteBuffer buffer = codec.getOutputBuffer(out);
                byte[] data = new byte[info.size];
                if (buffer != null) {
                    buffer.position(info.offset);
                    buffer.get(data);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    if (config != null) config[0] = data;
                } else if (data.length > 0) {
                    outputs.add(data);
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return outputs;
            }
        }
    }

    /**
     * Frequency from zero crossings and RMS, over the middle half of the
     * first channel, past the codec's priming delay (2112 samples).
     */
    private static double[] tone(List<byte[]> pcm, int channels) {
        int total = 0;
        for (byte[] piece : pcm) total += piece.length / 2;
        short[] samples = new short[total];
        int at = 0;
        for (byte[] piece : pcm) {
            ByteBuffer.wrap(piece).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples, at, piece.length / 2);
            at += piece.length / 2;
        }
        int frames = total / Math.max(1, channels);
        int from = Math.min(frames, frames / 4 + 2112);
        int to = Math.min(frames, from + frames / 2);
        int crossings = 0;
        double sum = 0;
        for (int frame = from; frame < to; frame++) {
            short now = samples[frame * channels];
            if (frame > from && (samples[(frame - 1) * channels] >= 0) != (now >= 0)) crossings++;
            sum += (double) now * now;
        }
        int span = Math.max(1, to - from);
        return new double[] {crossings / 2.0 * RATE / span, Math.sqrt(sum / span)};
    }

    /** An ADTS header (AAC-LC, 44.1 kHz, the channel count) before the access unit. */
    private static byte[] adts(byte[] unit) {
        int length = unit.length + 7;
        byte[] frame = new byte[length];
        frame[0] = (byte) 0xff;
        frame[1] = (byte) 0xf1;
        frame[2] = (byte) ((1 << 6) | (4 << 2) | (CHANNELS >> 2));
        frame[3] = (byte) (((CHANNELS & 3) << 6) | (length >> 11));
        frame[4] = (byte) ((length >> 3) & 0xff);
        frame[5] = (byte) (((length & 7) << 5) | 0x1f);
        frame[6] = (byte) 0xfc;
        System.arraycopy(unit, 0, frame, 7, unit.length);
        return frame;
    }
}

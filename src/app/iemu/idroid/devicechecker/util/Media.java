// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaCrypto;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** MediaCodec helpers shared by the codec checks. */
public final class Media {
    private Media() {
    }

    /** The codec of that name, aliases included; null when there is none. */
    public static MediaCodecInfo info(String name) {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
            if (info.getName().equals(name)) return info;
        }
        return null;
    }

    /** Every codec, aliases left out, that encodes or decodes the type. */
    public static List<MediaCodecInfo> codecs(String mime, boolean encoder) {
        List<MediaCodecInfo> found = new ArrayList<>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() != encoder || info.isAlias()) continue;
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(mime)) {
                    found.add(info);
                    break;
                }
            }
        }
        return found;
    }

    /** "c2.v4l2.avc.decoder (hardware, vendor)". */
    public static String describe(MediaCodecInfo info) {
        StringBuilder text = new StringBuilder(info.getName()).append(" (");
        text.append(info.isHardwareAccelerated() ? "hardware" : "not hardware");
        if (info.isSoftwareOnly()) text.append(", software only");
        if (info.isVendor()) text.append(", vendor");
        if (info.isAlias()) text.append(", alias of ").append(info.getCanonicalName());
        return text.append(')').toString();
    }

    public static String names(List<MediaCodecInfo> codecs) {
        if (codecs.isEmpty()) return "none";
        StringBuilder text = new StringBuilder();
        for (MediaCodecInfo info : codecs) text.append(text.length() == 0 ? "" : ", ").append(describe(info));
        return text.toString();
    }

    /** Selects the first track whose type starts with the prefix; -1 when there is none. */
    public static int selectTrack(MediaExtractor extractor, String prefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) {
                extractor.selectTrack(i);
                return i;
            }
        }
        return -1;
    }

    /** What a decode pass saw. */
    public static final class Decoded {
        public int samples;
        public int encryptedSamples;
        public int frames;
        public long firstFrameMs = -1;
        public long elapsedMs;
        /** Mean Y, U and V over the first frame's center, null when unreadable. */
        public int[] firstCenter;
        public MediaFormat outputFormat;

        public double fps() {
            return elapsedMs > 0 ? frames * 1000.0 / elapsedMs : 0;
        }
    }

    /** Queues the next input into the input buffer; returns false once it queued the end of stream. */
    public interface Feeder {
        boolean feed(MediaCodec codec, int index, Decoded progress) throws Exception;
    }

    /**
     * Decodes a track to ByteBuffer outputs (flexible YUV 4:2:0) and reads the
     * first frame's center. The codec is configured and started here and
     * released by the caller.
     */
    public static Decoded decode(final MediaExtractor extractor, MediaFormat format, MediaCodec codec,
                                 MediaCrypto crypto, CancellationSignal signal, long timeoutMs) throws Exception {
        MediaFormat configured = new MediaFormat(format);
        configured.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        codec.configure(configured, null, crypto, 0);
        codec.start();
        final MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
        return run(codec, new Feeder() {
            @Override
            public boolean feed(MediaCodec codec, int index, Decoded progress) {
                ByteBuffer buffer = codec.getInputBuffer(index);
                int size = extractor.readSampleData(buffer, 0);
                if (size < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    return false;
                }
                long time = extractor.getSampleTime();
                if (crypto != null && extractor.getSampleCryptoInfo(cryptoInfo)) {
                    progress.encryptedSamples++;
                    codec.queueSecureInputBuffer(index, 0, cryptoInfo, time, 0);
                } else {
                    codec.queueInputBuffer(index, 0, size, time, 0);
                }
                progress.samples++;
                extractor.advance();
                return true;
            }
        }, signal, timeoutMs);
    }

    /** Decodes access units held in memory, the codec configuration first. */
    public static Decoded decodeUnits(MediaCodec codec, MediaFormat format, final byte[] config, final List<byte[]> units,
                                      final List<Long> times, CancellationSignal signal, long timeoutMs) throws Exception {
        MediaFormat configured = new MediaFormat(format);
        configured.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        codec.configure(configured, null, null, 0);
        codec.start();
        final int[] next = {config == null ? 0 : -1};
        return run(codec, new Feeder() {
            @Override
            public boolean feed(MediaCodec codec, int index, Decoded progress) {
                int i = next[0]++;
                if (i >= units.size()) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    return false;
                }
                byte[] data = i < 0 ? config : units.get(i);
                codec.getInputBuffer(index).put(data);
                if (i < 0) {
                    codec.queueInputBuffer(index, 0, data.length, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
                } else {
                    codec.queueInputBuffer(index, 0, data.length, times.get(i), 0);
                    progress.samples++;
                }
                return true;
            }
        }, signal, timeoutMs);
    }

    private static Decoded run(MediaCodec codec, Feeder feeder, CancellationSignal signal, long timeoutMs) throws Exception {
        Decoded decoded = new Decoded();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long start = SystemClock.elapsedRealtime();
        boolean inputDone = false;
        while (true) {
            if (signal.isCanceled()) throw new OperationCanceledException();
            long now = SystemClock.elapsedRealtime();
            if (now - start > timeoutMs) {
                throw new IllegalStateException("the codec did not finish within " + timeoutMs / 1000 + " s ("
                        + decoded.frames + " frames out of " + decoded.samples + " samples)");
            }
            if (!inputDone) {
                int in = codec.dequeueInputBuffer(5_000);
                if (in >= 0) inputDone = !feeder.feed(codec, in, decoded);
            }
            int out = codec.dequeueOutputBuffer(info, 5_000);
            if (out >= 0) {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    decoded.frames++;
                    if (decoded.frames == 1) {
                        decoded.firstFrameMs = SystemClock.elapsedRealtime() - start;
                        decoded.firstCenter = center(codec, out, info);
                    }
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                decoded.outputFormat = codec.getOutputFormat();
            }
        }
        decoded.elapsedMs = SystemClock.elapsedRealtime() - start;
        if (decoded.outputFormat == null) decoded.outputFormat = codec.getOutputFormat();
        codec.stop();
        return decoded;
    }

    private static int[] center(MediaCodec codec, int index, MediaCodec.BufferInfo info) {
        Image image = codec.getOutputImage(index);
        if (image != null) {
            try {
                return Yuv.center(image);
            } finally {
                image.close();
            }
        }
        ByteBuffer buffer = codec.getOutputBuffer(index);
        return buffer == null ? null : Yuv.center(buffer, info.offset, codec.getOutputFormat(index));
    }
}

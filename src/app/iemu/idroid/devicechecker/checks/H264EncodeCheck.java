// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.opengl.GLES30;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import android.view.Surface;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Egl;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Media;
import app.iemu.idroid.devicechecker.util.Yuv;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Encodes 60 frames of 1280x720 H.264 with the device's encoder, then decodes
 * the result to check it: the frame count, and for YUV input the colour of
 * the center, which the moving bar never touches.
 */
public final class H264EncodeCheck extends Check {
    private static final String AVC = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final int FRAMES = 60;
    private static final int FPS = 30;
    /** The background: a colour that survives the encoder's quantization intact. */
    private static final int[] BACKGROUND = {81, 90, 240};
    private static final int BAR_Y = 200;

    public H264EncodeCheck() {
        super("encode_h264", Section.GRAPHICS, R.string.check_encode_h264, R.string.check_encode_h264_desc, Kind.AUTOMATIC);
    }

    /** The encoder's output: the codec configuration and each access unit with its time. */
    private static final class Encoded {
        byte[] config;
        final List<byte[]> units = new ArrayList<>();
        final List<Long> times = new ArrayList<>();
        long bytes;
        int keyFrames;
        int framesIn;
        long elapsedMs;
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        b.metric("encoders", Media.names(Media.codecs(AVC, true)));
        MediaFormat format = MediaFormat.createVideoFormat(AVC, WIDTH, HEIGHT);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        String name = list.findEncoderForFormat(format);
        if (name == null) return b.skip(Media.codecs(AVC, true).isEmpty() ? "No encoder for video/avc"
                : "No encoder accepts 1280x720 at 30 fps");
        MediaCodecInfo info = Media.info(name);
        b.metric("codec", name);
        int[] colors = info == null ? new int[0] : info.getCapabilitiesForType(AVC).colorFormats;
        boolean flexible = contains(colors, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        boolean surface = contains(colors, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        if (info != null) b.metric("hardware_accelerated", info.isHardwareAccelerated());
        b.metric("color_formats", Arrays.toString(colors));
        if (!flexible && !surface) return b.fail(name + " takes neither flexible YUV nor a Surface");
        b.metric("input", flexible ? "flexible YUV images" : "Surface (OpenGL ES)");

        reporter.progress(context.getString(R.string.encode_progress, FRAMES));
        Encoded encoded;
        MediaCodec encoder = MediaCodec.createByCodecName(name);
        try {
            encoded = flexible ? encodeImages(encoder, format, signal) : encodeSurface(encoder, format, signal);
        } finally {
            encoder.release();
        }
        double fps = encoded.elapsedMs > 0 ? encoded.framesIn * 1000.0 / encoded.elapsedMs : 0;
        b.metric("frames_in", encoded.framesIn).metric("frames_out", encoded.units.size())
                .metric("key_frames", encoded.keyFrames).metric("bytes", encoded.bytes)
                .metric("codec_config", encoded.config != null).metric("encode_fps", fps);
        b.key(Fmt.f0(fps) + " fps · " + Fmt.bytes(encoded.bytes));
        if (encoded.bytes == 0 || encoded.units.isEmpty()) return b.fail(name + " produced no output");

        // Decode the stream back: an encoder that writes something undecodable fails here.
        reporter.progress(context.getString(R.string.encode_verify_progress));
        MediaFormat decodeFormat = MediaFormat.createVideoFormat(AVC, WIDTH, HEIGHT);
        String decoderName = list.findDecoderForFormat(decodeFormat);
        String summary = name + ": " + encoded.units.size() + " frames, " + Fmt.bytes(encoded.bytes) + ", " + Fmt.f0(fps) + " fps";
        if (decoderName == null) return b.pass(summary + "; not decoded back (no decoder)");
        MediaCodec decoder = MediaCodec.createByCodecName(decoderName);
        Media.Decoded decoded;
        try {
            decoded = Media.decodeUnits(decoder, decodeFormat, encoded.config, encoded.units, encoded.times, signal, 30_000);
        } finally {
            decoder.release();
        }
        b.metric("decoded_frames", decoded.frames).metric("decoded_center", Yuv.text(decoded.firstCenter));
        if (decoded.frames != encoded.units.size()) {
            return b.fail(summary + "; decoding it back gave " + decoded.frames + " frames");
        }
        if (flexible) {
            b.metric("expected_center", Yuv.text(BACKGROUND));
            if (!Yuv.near(decoded.firstCenter, BACKGROUND, 12)) {
                return b.fail(summary + "; decoded back, the center is " + Yuv.text(decoded.firstCenter) + ", expected "
                        + Yuv.text(BACKGROUND));
            }
        }
        return b.pass(summary + "; decodes back to " + decoded.frames + " frames" + (flexible ? " with the right colour" : ""));
    }

    private static boolean contains(int[] values, int value) {
        for (int v : values) if (v == value) return true;
        return false;
    }

    /** YUV input through Image planes, written row by row with bulk copies. */
    private static Encoded encodeImages(MediaCodec codec, MediaFormat format, CancellationSignal signal) throws Exception {
        MediaFormat configured = new MediaFormat(format);
        configured.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        codec.configure(configured, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        Encoded encoded = new Encoded();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long start = SystemClock.elapsedRealtime();
        boolean inputDone = false;
        while (true) {
            check(signal, start, encoded);
            if (!inputDone) {
                int in = codec.dequeueInputBuffer(5_000);
                if (in >= 0) {
                    long time = encoded.framesIn * 1_000_000L / FPS;
                    if (encoded.framesIn < FRAMES) {
                        Image image = codec.getInputImage(in);
                        if (image == null) throw new IllegalStateException("the encoder gave no input image");
                        fill(image, encoded.framesIn);
                        codec.queueInputBuffer(in, 0, WIDTH * HEIGHT * 3 / 2, time, 0);
                        encoded.framesIn++;
                    } else {
                        codec.queueInputBuffer(in, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    }
                }
            }
            if (drain(codec, info, encoded, 5_000)) break;
        }
        encoded.elapsedMs = SystemClock.elapsedRealtime() - start;
        codec.stop();
        return encoded;
    }

    /** The background with a bright bar that moves along the top rows. */
    private static void fill(Image image, int frame) {
        Image.Plane[] planes = image.getPlanes();
        int barStart = 40 + frame * 16;
        int barEnd = barStart + 120;
        for (int p = 0; p < 3; p++) {
            Image.Plane plane = planes[p];
            int width = p == 0 ? WIDTH : WIDTH / 2;
            int height = p == 0 ? HEIGHT : HEIGHT / 2;
            int pixelStride = plane.getPixelStride();
            int length = (width - 1) * pixelStride + 1;
            // With interleaved chroma the gaps between this plane's samples
            // are the other plane's: they get the other plane's value.
            byte value = (byte) BACKGROUND[p];
            byte other = (byte) BACKGROUND[p == 1 ? 2 : 1];
            byte[] row = new byte[length];
            for (int i = 0; i < length; i++) row[i] = i % pixelStride == 0 ? value : other;
            byte[] bar = null;
            if (p == 0) {
                bar = row.clone();
                Arrays.fill(bar, barStart, Math.min(barEnd, length), (byte) BAR_Y);
            }
            ByteBuffer buffer = plane.getBuffer();
            for (int y = 0; y < height; y++) {
                buffer.position(y * plane.getRowStride());
                buffer.put(p == 0 && y >= 40 && y < 160 ? bar : row, 0, length);
            }
        }
    }

    /** Frames drawn with OpenGL ES into the encoder's input Surface. */
    private static Encoded encodeSurface(MediaCodec codec, MediaFormat format, CancellationSignal signal) throws Exception {
        MediaFormat configured = new MediaFormat(format);
        configured.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        codec.configure(configured, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        Surface input = codec.createInputSurface();
        codec.start();
        Encoded encoded = new Encoded();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long start = SystemClock.elapsedRealtime();
        Egl egl = new Egl(true, true);
        try {
            egl.window(input);
            for (int i = 0; i < FRAMES; i++) {
                check(signal, start, encoded);
                GLES30.glViewport(0, 0, WIDTH, HEIGHT);
                GLES30.glClearColor(0.1f, 0.3f, 0.8f, 1f);
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST);
                GLES30.glScissor(40 + i * 16, HEIGHT - 160, 120, 120);
                GLES30.glClearColor(1f, 1f, 1f, 1f);
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
                GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
                egl.presentationTime(i * 1_000_000_000L / FPS);
                egl.swap();
                encoded.framesIn++;
                drain(codec, info, encoded, 0);
            }
        } finally {
            egl.close();
        }
        codec.signalEndOfInputStream();
        while (!drain(codec, info, encoded, 10_000)) check(signal, start, encoded);
        encoded.elapsedMs = SystemClock.elapsedRealtime() - start;
        codec.stop();
        input.release();
        return encoded;
    }

    private static void check(CancellationSignal signal, long start, Encoded encoded) {
        if (signal.isCanceled()) throw new OperationCanceledException();
        if (SystemClock.elapsedRealtime() - start > 30_000) {
            throw new IllegalStateException("the encoder did not finish within 30 s (" + encoded.units.size() + " frames out)");
        }
    }

    /** Takes every output ready within the timeout; true once the end of stream came out. */
    private static boolean drain(MediaCodec codec, MediaCodec.BufferInfo info, Encoded encoded, long timeoutUs) {
        while (true) {
            int out = codec.dequeueOutputBuffer(info, timeoutUs);
            if (out < 0) return false;
            ByteBuffer buffer = codec.getOutputBuffer(out);
            byte[] data = new byte[info.size];
            if (buffer != null && info.size > 0) {
                buffer.position(info.offset);
                buffer.get(data);
            }
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                encoded.config = data;
            } else if (data.length > 0) {
                encoded.units.add(data);
                encoded.times.add(info.presentationTimeUs);
                encoded.bytes += data.length;
                if ((info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) encoded.keyFrames++;
            }
            codec.releaseOutputBuffer(out, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
            timeoutUs = 0;
        }
    }
}

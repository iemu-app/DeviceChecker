// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Assets;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Media;
import app.iemu.idroid.devicechecker.util.Yuv;

import java.util.List;

/**
 * Decodes one of the bundled samples (README.md has the ffmpeg commands):
 * 1280x720, 30 fps, 3 s, a flat background with a box moving along the top,
 * so every frame's center is the background colour. The image has no
 * software H.264 or HEVC decoder, so a missing decoder is a failure.
 */
abstract class VideoDecodeCheck extends Check {
    /** The background's Y, U and V as ffmpeg decodes both samples. */
    static final int[] SAMPLE_CENTER = {92, 162, 103};
    static final int SAMPLE_FRAMES = 90;
    private static final int TOLERANCE = 10;

    private final String mMime;
    private final String mAsset;

    VideoDecodeCheck(String id, int title, int description, String mime, String asset) {
        super(id, Section.GRAPHICS, title, description, Kind.AUTOMATIC);
        mMime = mime;
        mAsset = asset;
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.decode_progress, mAsset));
        Result.Builder b = Result.builder();
        List<MediaCodecInfo> decoders = Media.codecs(mMime, false);
        b.metric("decoders", Media.names(decoders));
        MediaExtractor extractor = Assets.extractor(context, mAsset);
        try {
            int track = Media.selectTrack(extractor, "video/");
            if (track < 0) return b.fail("The sample " + mAsset + " has no video track");
            MediaFormat format = extractor.getTrackFormat(track);
            String name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format);
            if (name == null) {
                return b.fail(decoders.isEmpty() ? "No decoder for " + mMime
                        : "No decoder accepts this 1280x720 " + mMime + " sample");
            }
            MediaCodecInfo info = Media.info(name);
            b.metric("codec", name);
            if (info != null) {
                b.metric("hardware_accelerated", info.isHardwareAccelerated()).metric("software_only", info.isSoftwareOnly())
                        .metric("vendor", info.isVendor());
            }
            MediaCodec codec = MediaCodec.createByCodecName(name);
            Media.Decoded decoded;
            try {
                decoded = Media.decode(extractor, format, codec, null, signal, 30_000);
            } catch (MediaCodec.CodecException e) {
                // A decoder the platform lists but cannot open (no video device behind it,
                // as in the iOS Simulator) fails here; the codec's name stays in the report.
                return b.fail(name + " failed: " + app.iemu.idroid.devicechecker.util.Errors.describe(e));
            } finally {
                codec.release();
            }
            b.metric("samples", decoded.samples).metric("frames", decoded.frames)
                    .metric("first_frame_ms", decoded.firstFrameMs).metric("decode_fps", decoded.fps())
                    .metric("first_frame_center", Yuv.text(decoded.firstCenter))
                    .metric("expected_center", Yuv.text(SAMPLE_CENTER));
            if (decoded.outputFormat != null) b.line("Output format: " + decoded.outputFormat);
            b.key(Fmt.f0(decoded.fps()) + " fps" + (info != null && info.isHardwareAccelerated() ? " · hw" : ""));
            String summary = name + ": " + decoded.frames + " of " + decoded.samples + " frames, " + Fmt.f0(decoded.fps()) + " fps";
            if (decoded.frames != decoded.samples || decoded.samples != SAMPLE_FRAMES) {
                return b.fail("Decoded " + decoded.frames + " frames of " + decoded.samples + " samples (the sample has "
                        + SAMPLE_FRAMES + ")");
            }
            if (decoded.firstCenter == null) return b.fail(summary + "; the first frame's pixels could not be read");
            if (!Yuv.near(decoded.firstCenter, SAMPLE_CENTER, TOLERANCE)) {
                return b.fail(summary + "; the first frame's center is " + Yuv.text(decoded.firstCenter) + ", expected "
                        + Yuv.text(SAMPLE_CENTER));
            }
            return b.pass(summary + ", colours correct");
        } finally {
            extractor.release();
        }
    }
}

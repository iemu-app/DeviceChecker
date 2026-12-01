// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.CancellationSignal;
import android.util.Range;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Media;

/**
 * Every codec MediaCodecList offers, with its kind and flags. The iDroid image
 * should list hardware H.264 and HEVC (VideoToolbox) and AudioToolbox's AAC,
 * and no software H.264, HEVC or AAC at all.
 */
public final class CodecsCheck extends Check {
    public CodecsCheck() {
        super("codecs", Section.GRAPHICS, R.string.check_codecs, R.string.check_codecs_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        int total = 0;
        int hardware = 0;
        int aliases = 0;
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
            total++;
            if (info.isAlias()) aliases++;
            if (info.isHardwareAccelerated() && !info.isAlias()) hardware++;
            StringBuilder line = new StringBuilder();
            line.append(info.isEncoder() ? "encoder " : "decoder ").append(Media.describe(info)).append(": ");
            String[] types = info.getSupportedTypes();
            for (int i = 0; i < types.length; i++) {
                line.append(i == 0 ? "" : ", ").append(types[i]);
                if (types[i].startsWith("video/")) {
                    try {
                        MediaCodecInfo.VideoCapabilities video = info.getCapabilitiesForType(types[i]).getVideoCapabilities();
                        if (video != null) {
                            Range<Integer> widths = video.getSupportedWidths();
                            Range<Integer> heights = video.getSupportedHeights();
                            Range<Integer> rates = video.getSupportedFrameRates();
                            line.append(" (up to ").append(widths.getUpper()).append('x').append(heights.getUpper())
                                    .append(", ").append(rates.getUpper()).append(" fps)");
                        }
                    } catch (IllegalArgumentException ignored) {
                        // A type without capabilities: listed without them.
                    }
                }
            }
            b.line(line.toString());
        }
        boolean avcDecoder = !Media.codecs(MediaFormat.MIMETYPE_VIDEO_AVC, false).isEmpty();
        boolean hevcDecoder = !Media.codecs(MediaFormat.MIMETYPE_VIDEO_HEVC, false).isEmpty();
        boolean avcEncoder = !Media.codecs(MediaFormat.MIMETYPE_VIDEO_AVC, true).isEmpty();
        boolean hevcEncoder = !Media.codecs(MediaFormat.MIMETYPE_VIDEO_HEVC, true).isEmpty();
        boolean aacDecoder = !Media.codecs(MediaFormat.MIMETYPE_AUDIO_AAC, false).isEmpty();
        boolean aacEncoder = !Media.codecs(MediaFormat.MIMETYPE_AUDIO_AAC, true).isEmpty();
        b.metric("codecs", total).metric("hardware", hardware).metric("aliases", aliases)
                .metric("avc_decoder", avcDecoder).metric("hevc_decoder", hevcDecoder)
                .metric("avc_encoder", avcEncoder).metric("hevc_encoder", hevcEncoder)
                .metric("aac_decoder", aacDecoder).metric("aac_encoder", aacEncoder)
                .metric("software_avc_or_hevc", softwareVideo());
        b.key(total + " codecs, " + hardware + " hardware");
        return b.info(total + " codecs (" + hardware + " hardware, " + aliases + " aliases); H.264 decoder "
                + yes(avcDecoder) + ", HEVC decoder " + yes(hevcDecoder) + ", H.264 encoder " + yes(avcEncoder)
                + ", AAC " + yes(aacDecoder && aacEncoder));
    }

    private static String yes(boolean value) {
        return value ? "yes" : "no";
    }

    /** Software H.264 or HEVC codecs, which the iDroid image leaves out; "none" when it does. */
    private static String softwareVideo() {
        StringBuilder found = new StringBuilder();
        String[] types = {MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC};
        for (String type : types) {
            for (boolean encoder : new boolean[] {false, true}) {
                for (MediaCodecInfo info : Media.codecs(type, encoder)) {
                    if (info.isSoftwareOnly()) found.append(found.length() == 0 ? "" : ", ").append(info.getName());
                }
            }
        }
        return found.length() == 0 ? "none" : found.toString();
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import java.nio.ByteBuffer;

/**
 * The mean Y, U and V over a frame's center, to compare a decoded frame with
 * the known colour of the sample. The samples keep their moving parts away
 * from the center, so every frame's center is the background colour.
 */
public final class Yuv {
    private Yuv() {
    }

    public static int[] center(Image image) {
        Rect crop = image.getCropRect();
        int cx = crop.centerX();
        int cy = crop.centerY();
        Image.Plane[] planes = image.getPlanes();
        if (planes.length < 3) return null;
        int[] yuv = new int[3];
        yuv[0] = mean(planes[0].getBuffer(), planes[0].getRowStride(), planes[0].getPixelStride(), cx, cy, 8);
        yuv[1] = mean(planes[1].getBuffer(), planes[1].getRowStride(), planes[1].getPixelStride(), cx / 2, cy / 2, 4);
        yuv[2] = mean(planes[2].getBuffer(), planes[2].getRowStride(), planes[2].getPixelStride(), cx / 2, cy / 2, 4);
        return yuv;
    }

    /**
     * The same from a ByteBuffer output, for a decoder that gives no Image:
     * the layout follows the output format. Such decoders still report the
     * deprecated planar and semi-planar 4:2:0 formats, so those are read here.
     */
    @SuppressWarnings("deprecation")
    public static int[] center(ByteBuffer buffer, int offset, MediaFormat format) {
        if (format == null || !format.containsKey(MediaFormat.KEY_COLOR_FORMAT)) return null;
        int color = format.getInteger(MediaFormat.KEY_COLOR_FORMAT);
        int width = format.getInteger(MediaFormat.KEY_WIDTH);
        int height = format.getInteger(MediaFormat.KEY_HEIGHT);
        int stride = format.containsKey(MediaFormat.KEY_STRIDE) ? format.getInteger(MediaFormat.KEY_STRIDE) : width;
        int slice = format.containsKey(MediaFormat.KEY_SLICE_HEIGHT) ? format.getInteger(MediaFormat.KEY_SLICE_HEIGHT) : height;
        if (stride <= 0) stride = width;
        if (slice <= 0) slice = height;
        int cx = width / 2;
        int cy = height / 2;
        ByteBuffer frame = buffer.duplicate();
        frame.position(offset);
        ByteBuffer y = frame.slice();
        int[] yuv = new int[3];
        yuv[0] = mean(y, stride, 1, cx, cy, 8);
        int chroma = stride * slice;
        if (color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            int quarter = (stride / 2) * (slice / 2);
            yuv[1] = mean(at(y, chroma), stride / 2, 1, cx / 2, cy / 2, 4);
            yuv[2] = mean(at(y, chroma + quarter), stride / 2, 1, cx / 2, cy / 2, 4);
        } else if (color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
            yuv[1] = mean(at(y, chroma), stride, 2, cx / 2, cy / 2, 4);
            yuv[2] = mean(at(y, chroma + 1), stride, 2, cx / 2, cy / 2, 4);
        } else {
            return null;
        }
        return yuv;
    }

    public static boolean near(int[] got, int[] want, int tolerance) {
        if (got == null) return false;
        for (int i = 0; i < 3; i++) if (Math.abs(got[i] - want[i]) > tolerance) return false;
        return true;
    }

    public static String text(int[] yuv) {
        return yuv == null ? "unknown" : "Y=" + yuv[0] + " U=" + yuv[1] + " V=" + yuv[2];
    }

    private static ByteBuffer at(ByteBuffer buffer, int offset) {
        ByteBuffer copy = buffer.duplicate();
        copy.position(offset);
        return copy.slice();
    }

    private static int mean(ByteBuffer plane, int rowStride, int pixelStride, int cx, int cy, int half) {
        long sum = 0;
        int count = 0;
        for (int y = cy - half; y < cy + half; y++) {
            for (int x = cx - half; x < cx + half; x++) {
                sum += plane.get(y * rowStride + x * pixelStride) & 0xff;
                count++;
            }
        }
        return (int) Math.round((double) sum / count);
    }
}

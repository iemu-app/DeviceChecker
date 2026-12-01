// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.media.MediaFormat;

import app.iemu.idroid.devicechecker.R;

/** H.264 High profile through the device's decoder (VideoToolbox on iDroid). */
public final class H264DecodeCheck extends VideoDecodeCheck {
    public H264DecodeCheck() {
        super("decode_h264", R.string.check_decode_h264, R.string.check_decode_h264_desc, MediaFormat.MIMETYPE_VIDEO_AVC, "h264.mp4");
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.media.MediaFormat;

import app.iemu.idroid.devicechecker.R;

/** HEVC Main profile ("hvc1") through the device's decoder (VideoToolbox on iDroid). */
public final class HevcDecodeCheck extends VideoDecodeCheck {
    public HevcDecodeCheck() {
        super("decode_hevc", R.string.check_decode_hevc, R.string.check_decode_hevc_desc, MediaFormat.MIMETYPE_VIDEO_HEVC, "hevc.mp4");
    }
}

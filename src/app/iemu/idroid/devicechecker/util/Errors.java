// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.media.MediaCodec;

/** How a failure reads in a report. */
public final class Errors {
    private Errors() {}

    /**
     * The exception's class and message; a codec's own error code and
     * diagnostic string too, since its message is usually empty.
     */
    public static String describe(Throwable t) {
        String message = t.getMessage();
        String text = t.getClass().getSimpleName() + (message == null || message.isEmpty() ? "" : ": " + message);
        if (t instanceof MediaCodec.CodecException) {
            MediaCodec.CodecException codec = (MediaCodec.CodecException) t;
            text += " (error " + codec.getErrorCode() + ", " + codec.getDiagnosticInfo()
                    + (codec.isTransient() ? ", transient" : codec.isRecoverable() ? ", recoverable" : "") + ")";
        }
        return text;
    }
}

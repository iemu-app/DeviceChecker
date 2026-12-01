// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaExtractor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** The media samples in the APK's assets. */
public final class Assets {
    private Assets() {
    }

    /**
     * An extractor over an asset. The APK stores the samples uncompressed, so
     * the extractor reads them in place; a build that compressed them still
     * works, from a copy in the cache.
     */
    public static MediaExtractor extractor(Context context, String name) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            try (AssetFileDescriptor fd = context.getAssets().openFd(name)) {
                extractor.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            } catch (IOException compressed) {
                extractor.setDataSource(copy(context, name).getPath());
            }
            return extractor;
        } catch (IOException | RuntimeException e) {
            extractor.release();
            throw e;
        }
    }

    private static File copy(Context context, String name) throws IOException {
        File file = new File(context.getCacheDir(), "asset-" + name);
        try (InputStream in = context.getAssets().open(name); OutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        }
        return file;
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 of byte arrays and streams. */
public final class Hashes {
    private Hashes() {
    }

    /** The digest of a stream and the number of bytes it held. */
    public static final class Digest {
        public final String sha256;
        public final long size;

        Digest(String sha256, long size) {
            this.sha256 = sha256;
            this.size = size;
        }
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256(byte[] data) {
        return Fmt.hex(sha256().digest(data));
    }

    /** Reads the stream to its end and closes it. */
    public static Digest sha256(InputStream in) throws IOException {
        MessageDigest digest = sha256();
        long size = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream stream = in) {
            for (int n; (n = stream.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
                size += n;
            }
        }
        return new Digest(Fmt.hex(digest.digest()), size);
    }
}

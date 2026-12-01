// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import java.security.SecureRandom;

/** Short random tokens the person compares by eye: no 0/O or 1/I to confuse. */
public final class Tokens {
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Tokens() {
    }

    public static String token(int length) {
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) text.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return text.toString();
    }
}

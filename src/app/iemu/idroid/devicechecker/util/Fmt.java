// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import java.util.Locale;

/** Number formatting for results: always Locale.ROOT, so every report reads alike. */
public final class Fmt {
    private Fmt() {
    }

    public static String f(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }

    public static String f0(double value) {
        return f(value, 0);
    }

    public static String f1(double value) {
        return f(value, 1);
    }

    public static String f2(double value) {
        return f(value, 2);
    }

    /** A size in bytes with a decimal unit: 812 B, 45.3 kB, 2.10 MB. */
    public static String bytes(long n) {
        if (n < 1000) return n + " B";
        if (n < 1000_000) return f1(n / 1e3) + " kB";
        if (n < 1000_000_000) return f2(n / 1e6) + " MB";
        return f2(n / 1e9) + " GB";
    }

    /** A duration: 850 ms, 2.4 s, 5:07. */
    public static String duration(long ms) {
        if (ms < 1000) return ms + " ms";
        if (ms < 60_000) return f1(ms / 1000.0) + " s";
        long s = ms / 1000;
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    public static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) text.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return text.toString();
    }

    public static byte[] unhex(String text) {
        byte[] bytes = new byte[text.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(text.substring(2 * i, 2 * i + 2), 16);
        return bytes;
    }

    /** Text the person typed or the system returned, quoted with its control characters escaped. */
    public static String quote(CharSequence text) {
        if (text == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20 || (c >= 0x7f && c < 0xa0)) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    public static String yesNo(boolean value) {
        return value ? "yes" : "no";
    }
}

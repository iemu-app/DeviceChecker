// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * System properties and small system files, as an ordinary app can read them.
 * The public SDK has no property API, so properties come from running
 * /system/bin/getprop, which shows only what SELinux lets this app read.
 */
public final class Shell {
    private static final Pattern PROPERTY = Pattern.compile("^\\[([^\\]]+)\\]: \\[(.*)\\]$");

    private Shell() {
    }

    /** The property's value; empty when it is unset or unreadable. */
    public static String getprop(String name) {
        try {
            return run("/system/bin/getprop", name).trim();
        } catch (IOException e) {
            return "(getprop failed: " + e.getMessage() + ")";
        }
    }

    /** Every property this app can read, sorted by name. */
    public static Map<String, String> props() {
        Map<String, String> props = new TreeMap<>();
        try {
            for (String line : run("/system/bin/getprop").split("\n")) {
                Matcher m = PROPERTY.matcher(line);
                if (m.matches()) props.put(m.group(1), m.group(2));
            }
        } catch (IOException ignored) {
            // An empty map: the caller reports what it could not read.
        }
        return props;
    }

    /** A small file's text, at most limit bytes; null when it cannot be read. */
    public static String read(String path, int limit) {
        try (InputStream in = new FileInputStream(path)) {
            return new String(readAll(in, limit), StandardCharsets.UTF_8);
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static String run(String... command) throws IOException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            byte[] output = readAll(process.getInputStream(), 1 << 20);
            if (!process.waitFor(3, TimeUnit.SECONDS)) throw new IOException("timed out");
            return new String(output, StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } finally {
            process.destroy();
        }
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; out.size() < limit && (n = in.read(buffer, 0, Math.min(buffer.length, limit - out.size()))) > 0; ) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}

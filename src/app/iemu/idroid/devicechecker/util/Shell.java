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

    /** How a command ended: its exit status (-1 when it ran out of time or did not start) and its output. */
    public static final class Outcome {
        public final int exit;
        public final String output;
        public final boolean timedOut;

        Outcome(int exit, String output, boolean timedOut) {
            this.exit = exit;
            this.output = output;
            this.timedOut = timedOut;
        }
    }

    /** An outcome reported by another process. */
    public static Outcome outcome(int exit, String output, boolean timedOut) {
        return new Outcome(exit, output, timedOut);
    }

    /**
     * Runs a command as this app, with its output and errors together, and
     * ends it after timeoutMs: a command that waits for something (su asking
     * for a grant) cannot hold the check.
     */
    public static Outcome command(long timeoutMs, String... command) throws InterruptedException {
        final Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            return new Outcome(-1, e.getMessage() == null ? "could not start" : e.getMessage(), false);
        }
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] all = readAll(process.getInputStream(), 1 << 16);
                    synchronized (output) {
                        output.write(all, 0, all.length);
                    }
                } catch (IOException ignored) {
                    // What was read so far stands.
                }
            }
        }, "DeviceChecker command");
        reader.start();
        try {
            boolean ended = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!ended) process.destroyForcibly();
            reader.join(1000);
            String text;
            synchronized (output) {
                text = new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
            }
            return new Outcome(ended ? process.exitValue() : -1, text, !ended);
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

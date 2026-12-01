// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.StatFs;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.CRC32;

/**
 * Storage throughput in /data (the app's files) and in the shared storage
 * (the app's external files), both folders of the iOS app on iDroid: a 64 MiB
 * file written with fsync and read back, then small files each with fsync.
 * It also writes into the app's own Android/data, Android/media and
 * Android/obb folders, which apps expect to be able to.
 */
public final class StorageCheck extends Check {
    private static final int CHUNK = 1 << 20;
    private static final int CHUNKS = 64;
    private static final long SMALL_FILES_MS = 3000;

    public StorageCheck() {
        super("storage", Section.SYSTEM, R.string.check_storage, R.string.check_storage_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        byte[] chunk = new byte[CHUNK];
        new Random(7).nextBytes(chunk);
        boolean ok = true;
        String key = null;
        StringBuilder summary = new StringBuilder();
        String[] names = {"data", "sdcard"};
        File[] dirs = {context.getFilesDir(), context.getExternalFilesDir(null)};
        for (int t = 0; t < dirs.length; t++) {
            String name = names[t];
            File dir = dirs[t];
            if (dir == null) {
                b.metric(name, "unavailable");
                summary.append(name).append(": unavailable; ");
                ok = false;
                continue;
            }
            b.metric(name + "_path", dir.getPath());
            if (new StatFs(dir.getPath()).getAvailableBytes() < (CHUNKS + 32L) * CHUNK) {
                b.metric(name, "skipped: less than 96 MiB free");
                summary.append(name).append(": not enough space; ");
                continue;
            }
            try {
                reporter.progress(context.getString(R.string.storage_progress_large, name));
                double[] large = large(dir, chunk, signal);
                reporter.progress(context.getString(R.string.storage_progress_small, name));
                double small = small(dir, signal);
                b.metric(name + "_write_mb_s", large[0]).metric(name + "_read_mb_s", large[1])
                        .metric(name + "_small_files_per_s", small);
                summary.append(String.format(java.util.Locale.ROOT, "%s: write %s MB/s, read %s MB/s, %s small files/s; ",
                        name, Fmt.f0(large[0]), Fmt.f0(large[1]), Fmt.f0(small)));
                if (key == null) key = "W " + Fmt.f0(large[0]) + " / R " + Fmt.f0(large[1]) + " MB/s";
            } catch (IOException e) {
                ok = false;
                b.metric(name, "error: " + e.getMessage());
                summary.append(name).append(": ").append(e.getMessage()).append("; ");
            }
        }
        b.line("Reads follow the writes at once, so the guest's page cache may serve them.");
        b.line("Small files: 4 KiB each, written with fsync, for %d s.", SMALL_FILES_MS / 1000);

        // The app's own folders in the shared storage.
        File[] own = {context.getExternalFilesDir(null), context.getExternalCacheDir(), mediaDir(context), context.getObbDir()};
        String[] ownNames = {"Android/data files", "Android/data cache", "Android/media", "Android/obb"};
        for (int i = 0; i < own.length; i++) {
            String outcome = probe(own[i]);
            b.metric("write " + ownNames[i], outcome);
            if (!outcome.startsWith("ok")) ok = false;
        }
        b.key(key);
        String text = summary.toString().replaceAll("; $", "");
        return ok ? b.pass(text) : b.fail(text.isEmpty() ? "A storage folder failed" : text);
    }

    /** {write MB/s with fsync, read MB/s}; the data read back must match. */
    private static double[] large(File dir, byte[] chunk, CancellationSignal signal) throws IOException {
        File file = new File(dir, "devicechecker-storage.bin");
        try {
            CRC32 written = new CRC32();
            long begin = SystemClock.elapsedRealtimeNanos();
            try (FileOutputStream out = new FileOutputStream(file)) {
                for (int i = 0; i < CHUNKS; i++) {
                    if (signal.isCanceled()) throw new OperationCanceledException();
                    chunk[0] = (byte) i;
                    out.write(chunk);
                    written.update(chunk);
                }
                out.getFD().sync();
            }
            double write = (double) CHUNKS * CHUNK / ((SystemClock.elapsedRealtimeNanos() - begin) / 1e9) / 1e6;
            CRC32 read = new CRC32();
            byte[] buffer = new byte[CHUNK];
            long total = 0;
            begin = SystemClock.elapsedRealtimeNanos();
            try (FileInputStream in = new FileInputStream(file)) {
                for (int n; (n = in.read(buffer)) > 0; ) {
                    if (signal.isCanceled()) throw new OperationCanceledException();
                    read.update(buffer, 0, n);
                    total += n;
                }
            }
            double rate = total / ((SystemClock.elapsedRealtimeNanos() - begin) / 1e9) / 1e6;
            if (total != (long) CHUNKS * CHUNK || read.getValue() != written.getValue()) {
                throw new IOException("read back " + total + " bytes that differ from what was written");
            }
            return new double[] {write, rate};
        } finally {
            file.delete();
        }
    }

    /** Small files per second, each 4 KiB written and synced, then all deleted. */
    private static double small(File dir, CancellationSignal signal) throws IOException {
        File folder = new File(dir, "devicechecker-small");
        folder.mkdirs();
        byte[] data = new byte[4096];
        Arrays.fill(data, (byte) 'd');
        int count = 0;
        long begin = SystemClock.elapsedRealtimeNanos();
        long end = begin + SMALL_FILES_MS * 1_000_000L;
        try {
            while (SystemClock.elapsedRealtimeNanos() < end && count < 5000) {
                if (signal.isCanceled()) throw new OperationCanceledException();
                try (FileOutputStream out = new FileOutputStream(new File(folder, "f" + count))) {
                    out.write(data);
                    out.getFD().sync();
                }
                count++;
            }
            return count / ((SystemClock.elapsedRealtimeNanos() - begin) / 1e9);
        } finally {
            File[] files = folder.listFiles();
            if (files != null) for (File f : files) f.delete();
            folder.delete();
        }
    }

    /**
     * The app's Android/media folder. Its getter is deprecated in favour of
     * MediaStore, but apps still write there and expect it to work.
     */
    @SuppressWarnings("deprecation")
    private static File mediaDir(Context context) {
        File[] dirs = context.getExternalMediaDirs();
        return dirs.length > 0 ? dirs[0] : null;
    }

    /** Writes and reads back a small file in the folder: "ok" or what went wrong. */
    private static String probe(File dir) {
        if (dir == null) return "no folder";
        File file = new File(dir, "devicechecker-probe.txt");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return "cannot create " + dir;
            byte[] data = "DeviceChecker".getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(data);
            }
            byte[] back = new byte[data.length];
            int n;
            try (FileInputStream in = new FileInputStream(file)) {
                n = in.read(back);
            }
            return n == data.length && Arrays.equals(back, data) ? "ok (" + dir + ")" : "read back differs";
        } catch (IOException | SecurityException e) {
            return "error: " + e.getMessage();
        } finally {
            file.delete();
        }
    }
}

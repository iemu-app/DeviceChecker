// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Hashes;
import app.iemu.idroid.devicechecker.util.Shell;

import java.security.MessageDigest;
import java.util.Random;
import java.util.concurrent.CountDownLatch;

/**
 * CPU throughput on one core and on all of them. SHA-256 runs in Conscrypt's
 * native BoringSSL, so it measures native code; the integer loop is this
 * app's own Java, so it also shows whether ART compiled the app ahead of time.
 */
public final class CpuCheck extends Check {
    private static final long SHA_MS = 2000;
    private static final long JAVA_MS = 1000;

    public CpuCheck() {
        super("cpu", Section.SYSTEM, R.string.check_cpu, R.string.check_cpu_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        int cpus = Runtime.getRuntime().availableProcessors();
        byte[] data = new byte[1 << 20];
        new Random(1).nextBytes(data);
        Result.Builder b = Result.builder();

        reporter.progress(context.getString(R.string.cpu_progress_one));
        double sha1 = rate(true, data, 1, SHA_MS, signal);
        reporter.progress(context.getString(R.string.cpu_progress_all, cpus));
        double shaN = rate(true, data, cpus, SHA_MS, signal);
        reporter.progress(context.getString(R.string.cpu_progress_java));
        double java1 = rate(false, data, 1, JAVA_MS, signal);
        double javaN = rate(false, data, cpus, JAVA_MS, signal);

        b.metric("cpu_count", cpus)
                .metric("sha256_one_core_mb_s", sha1).metric("sha256_all_cores_mb_s", shaN)
                .metric("sha256_scaling", shaN / sha1)
                .metric("java_int_one_core_mb_s", java1).metric("java_int_all_cores_mb_s", javaN)
                .metric("java_int_scaling", javaN / java1)
                .metric("app_compiled_ahead_of_time", compiled());
        b.key(Fmt.f0(sha1) + " / " + Fmt.f0(shaN) + " MB/s");
        return b.pass(String.format(java.util.Locale.ROOT,
                "SHA-256 %s MB/s on one core, %s MB/s on %d (x%s); Java integer loop %s / %s MB/s",
                Fmt.f0(sha1), Fmt.f0(shaN), cpus, Fmt.f1(shaN / sha1), Fmt.f0(java1), Fmt.f0(javaN)));
    }

    /** Whether ART mapped compiled code (an .odex) for this app, from /proc/self/maps. */
    private static String compiled() {
        String maps = Shell.read("/proc/self/maps", 4 << 20);
        if (maps == null) return "unknown";
        for (String line : maps.split("\n")) {
            if (line.contains("app.iemu.idroid.devicechecker") && line.endsWith(".odex")) return "yes (" + line.substring(line.lastIndexOf(' ') + 1) + ")";
        }
        return "no odex mapped (interpreted, or compiled into the boot image)";
    }

    /** MB/s summed over the threads, each running the workload for about ms milliseconds. */
    private static double rate(final boolean sha, final byte[] data, int threads, final long ms,
                               final CancellationSignal signal) throws InterruptedException {
        final double[] rates = new double[threads];
        final CountDownLatch start = new CountDownLatch(1);
        Thread[] workers = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            final int index = i;
            workers[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    rates[index] = sha ? sha(data, ms, signal) : integers(data, ms, signal);
                }
            }, "cpu-" + i);
            workers[i].start();
        }
        start.countDown();
        for (Thread worker : workers) worker.join();
        if (signal.isCanceled()) throw new OperationCanceledException();
        double total = 0;
        for (double rate : rates) total += rate;
        return total;
    }

    private static double sha(byte[] data, long ms, CancellationSignal signal) {
        MessageDigest digest = Hashes.sha256();
        long begin = SystemClock.elapsedRealtimeNanos();
        long end = begin + ms * 1_000_000L;
        long bytes = 0;
        long now;
        do {
            digest.update(data);
            bytes += data.length;
            now = SystemClock.elapsedRealtimeNanos();
        } while (now < end && !signal.isCanceled());
        digest.digest();
        return bytes / ((now - begin) / 1e9) / 1e6;
    }

    private static volatile long sSink;

    /** A multiply-xorshift mix over the data: integer work the compiler cannot drop. */
    private static double integers(byte[] data, long ms, CancellationSignal signal) {
        long begin = SystemClock.elapsedRealtimeNanos();
        long end = begin + ms * 1_000_000L;
        long bytes = 0;
        long x = 0x9E3779B97F4A7C15L;
        long now;
        do {
            for (int i = 0; i < data.length; i++) {
                x ^= data[i];
                x *= 0xBF58476D1CE4E5B9L;
                x ^= x >>> 31;
            }
            bytes += data.length;
            now = SystemClock.elapsedRealtimeNanos();
        } while (now < end && !signal.isCanceled());
        sSink = x;
        return bytes / ((now - begin) / 1e9) / 1e6;
    }
}

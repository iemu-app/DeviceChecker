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

import java.util.Arrays;

/**
 * Memory bandwidth from System.arraycopy over buffers larger than the
 * caches, and over a small buffer that stays in them for comparison. The
 * guest's memory goes through the host's software MMU, which this shows.
 */
public final class MemoryCheck extends Check {
    public MemoryCheck() {
        super("memory", Section.SYSTEM, R.string.check_memory, R.string.check_memory_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.memory_progress));
        long heap = Runtime.getRuntime().maxMemory();
        // Two buffers, together at most a third of the heap, at most 64 MiB each.
        int size = (int) Math.min(64L << 20, heap / 6) & ~0xfffff;
        if (size < (8 << 20)) return Result.builder().metric("heap_mb", heap >> 20).skip("The Java heap is too small for the test");
        byte[] source = new byte[size];
        byte[] target = new byte[size];
        Arrays.fill(source, (byte) 0x5a);
        System.arraycopy(source, 0, target, 0, size);

        double large = copyRate(source, target, size, 2000, signal);
        double fill = fillRate(target, size, 1000, signal);
        double small = copyRate(source, target, 256 * 1024, 1000, signal);
        Result.Builder b = Result.builder()
                .metric("buffer_mb", size >> 20)
                .metric("copy_large_gb_s", large)
                .metric("fill_large_gb_s", fill)
                .metric("copy_256k_gb_s", small);
        b.line("Copy bandwidth counts the bytes copied once (each is read and written).");
        b.key(Fmt.f2(large) + " GB/s");
        return b.pass("Copy " + Fmt.f2(large) + " GB/s over " + (size >> 20) + " MiB, fill " + Fmt.f2(fill)
                + " GB/s, copy within the caches " + Fmt.f2(small) + " GB/s");
    }

    private static double copyRate(byte[] source, byte[] target, int length, long ms, CancellationSignal signal) {
        long begin = SystemClock.elapsedRealtimeNanos();
        long end = begin + ms * 1_000_000L;
        long bytes = 0;
        long now;
        do {
            if (signal.isCanceled()) throw new OperationCanceledException();
            System.arraycopy(source, 0, target, 0, length);
            bytes += length;
            now = SystemClock.elapsedRealtimeNanos();
        } while (now < end);
        return bytes / ((now - begin) / 1e9) / 1e9;
    }

    private static double fillRate(byte[] target, int length, long ms, CancellationSignal signal) {
        long begin = SystemClock.elapsedRealtimeNanos();
        long end = begin + ms * 1_000_000L;
        long bytes = 0;
        long now;
        byte value = 0;
        do {
            if (signal.isCanceled()) throw new OperationCanceledException();
            Arrays.fill(target, 0, length, value++);
            bytes += length;
            now = SystemClock.elapsedRealtimeNanos();
        } while (now < end);
        return bytes / ((now - begin) / 1e9) / 1e9;
    }
}

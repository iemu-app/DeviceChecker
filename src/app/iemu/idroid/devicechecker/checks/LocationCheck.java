// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A fresh fix from the "gps" and "network" providers, which iDroid serves
 * from iOS's Core Location. The report has the accuracy and the time to the
 * fix, never the coordinates.
 */
public final class LocationCheck extends Check {
    private static final long TIMEOUT_S = 35;

    public LocationCheck() {
        super("location", Section.AUDIO, R.string.check_location, R.string.check_location_desc, Kind.AUTOMATIC);
    }

    @Override
    public String[] permissions() {
        return new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        LocationManager manager = context.getSystemService(LocationManager.class);
        boolean fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        b.metric("precise_permission", fine).metric("location_enabled", manager.isLocationEnabled());
        List<String> all = manager.getAllProviders();
        StringBuilder providers = new StringBuilder();
        for (String provider : all) {
            providers.append(providers.length() == 0 ? "" : ", ").append(provider).append(manager.isProviderEnabled(provider) ? " (on)" : " (off)");
        }
        b.metric("providers", providers.toString());
        if (!manager.isLocationEnabled()) return b.skip("Location is off in Android's settings");

        List<String> wanted = new ArrayList<>();
        if (fine && all.contains(LocationManager.GPS_PROVIDER)) wanted.add(LocationManager.GPS_PROVIDER);
        if (all.contains(LocationManager.NETWORK_PROVIDER)) wanted.add(LocationManager.NETWORK_PROVIDER);
        if (wanted.isEmpty()) return b.fail("No gps or network provider to ask");

        reporter.progress(context.getString(R.string.location_progress));
        final CountDownLatch done = new CountDownLatch(wanted.size());
        final Location[] fixes = new Location[wanted.size()];
        final long[] times = new long[wanted.size()];
        final long start = SystemClock.elapsedRealtime();
        List<CancellationSignal> requests = new ArrayList<>();
        for (int i = 0; i < wanted.size(); i++) {
            final int index = i;
            CancellationSignal request = new CancellationSignal();
            requests.add(request);
            manager.getCurrentLocation(wanted.get(i), request, context.getMainExecutor(), new Consumer<Location>() {
                @Override
                public void accept(Location location) {
                    fixes[index] = location;
                    times[index] = SystemClock.elapsedRealtime() - start;
                    done.countDown();
                }
            });
        }
        try {
            done.await(TIMEOUT_S, TimeUnit.SECONDS);
        } finally {
            for (CancellationSignal request : requests) request.cancel();
        }

        int got = 0;
        String key = null;
        StringBuilder summary = new StringBuilder();
        for (int i = 0; i < wanted.size(); i++) {
            String provider = wanted.get(i);
            Location fix = fixes[i];
            if (fix == null) {
                b.metric(provider, "no fix within " + TIMEOUT_S + " s");
                summary.append(provider).append(": no fix; ");
                continue;
            }
            got++;
            long ageMs = (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()) / 1_000_000;
            boolean mock = Build.VERSION.SDK_INT >= 31 ? fix.isMock() : legacyMock(fix);
            b.metric(provider + "_time_to_fix_ms", times[i]).metric(provider + "_accuracy_m", fix.getAccuracy())
                    .metric(provider + "_age_ms", ageMs).metric(provider + "_has_altitude", fix.hasAltitude())
                    .metric(provider + "_has_speed", fix.hasSpeed()).metric(provider + "_mock", mock);
            summary.append(String.format(java.util.Locale.ROOT, "%s: ±%s m in %s; ", provider, Fmt.f0(fix.getAccuracy()),
                    Fmt.duration(times[i])));
            if (key == null) key = "±" + Fmt.f0(fix.getAccuracy()) + " m in " + Fmt.duration(times[i]);
        }
        if (!fine) b.line("Only approximate location was allowed, so the gps provider was not asked.");
        b.line("Coordinates are left out of the report on purpose.");
        b.key(key);
        String text = summary.toString().replaceAll("; $", "");
        return got > 0 ? b.pass(text) : b.fail(text + " (did iOS allow iDroid Emu to use your location?)");
    }

    @SuppressWarnings("deprecation")
    private static boolean legacyMock(Location location) {
        return location.isFromMockProvider();
    }
}

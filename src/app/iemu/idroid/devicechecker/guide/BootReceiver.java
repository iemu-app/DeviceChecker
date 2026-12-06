// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.util.Shell;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Records when a boot finished, on the kernel's clock: the guided run's boot
 * time, with the boot's settings. The manifest disables it, and Guide enables
 * it only while a guided run is under way, so no other boot starts
 * DeviceChecker.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        final Context app = context.getApplicationContext();
        final Store store = new Store(app);
        final JSONObject boot;
        try {
            boot = new JSONObject()
                    .put("count", BootState.bootCount(app))
                    .put("completed_ms", SystemClock.elapsedRealtime())
                    .put("at", System.currentTimeMillis())
                    .put("net_mode", BootState.netMode())
                    .put("root", BootState.Root.UNKNOWN.report)
                    .put("build", Shell.getprop("ro.build.display.id"));
        } catch (JSONException e) {
            // Nothing recorded: the boot step asks for another boot.
            return;
        }
        // The end of the boot counts at once; the Root switch follows once su answered.
        store.putObject(Store.BOOT, boot);
        final PendingResult pending = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boot.put("root", BootState.root(app, store).report);
                    store.putObject(Store.BOOT, boot);
                } catch (InterruptedException | JSONException ignored) {
                    // The record keeps root unknown.
                } finally {
                    pending.finish();
                }
            }
        }, "DeviceChecker boot record").start();
    }
}

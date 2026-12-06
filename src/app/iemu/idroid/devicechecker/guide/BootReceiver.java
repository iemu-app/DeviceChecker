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
        Context app = context.getApplicationContext();
        JSONObject boot;
        try {
            boot = new JSONObject()
                    .put("count", BootState.bootCount(app))
                    .put("completed_ms", SystemClock.elapsedRealtime())
                    .put("at", System.currentTimeMillis())
                    .put("net_mode", BootState.netMode())
                    .put("build", Shell.getprop("ro.build.display.id"));
        } catch (JSONException e) {
            // Nothing recorded: the boot step asks for another boot.
            return;
        }
        new Store(app).putObject(Store.BOOT, boot);
    }
}

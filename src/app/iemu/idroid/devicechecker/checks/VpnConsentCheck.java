// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.ActivityResult;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Errors;

/**
 * VPN consent is declined: iDroid's applications reach the network through
 * the iPhone's own sockets, never the guest's routes, so a VPN's tunnel would
 * carry none of their traffic. VpnService.prepare hands out IDroidHost's
 * consent screen, which answers at once as a person who said no. Any other
 * screen waits for a person and is not opened, so automation never hangs.
 */
public final class VpnConsentCheck extends Check {
    private static final String HOST_PACKAGE = "app.iemu.idroid.host";

    public VpnConsentCheck() {
        super("vpn_consent", Section.NETWORK, R.string.check_vpn_consent, R.string.check_vpn_consent_desc,
                Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        reporter.progress(context.getString(R.string.vpn_progress));
        Intent consent = VpnService.prepare(context);
        if (consent == null) {
            b.key("consent held");
            return b.fail("DeviceChecker already holds VPN consent: Android would let it set up a VPN");
        }
        ComponentName screen = consent.getComponent();
        String name = screen == null ? "none" : screen.flattenToShortString();
        b.metric("consent_screen", name);
        if (screen == null || !HOST_PACKAGE.equals(screen.getPackageName())) {
            b.key("not iDroid's screen");
            return b.fail("VPN consent goes to " + name + ", which asks a person, not to iDroid's screen that declines it");
        }
        long start = SystemClock.elapsedRealtime();
        ActivityResult result;
        try {
            result = reporter.startForResult(consent);
        } catch (ActivityNotFoundException | SecurityException e) {
            b.key("not opened");
            return b.fail("The consent screen did not open: " + Errors.describe(e));
        }
        long ms = SystemClock.elapsedRealtime() - start;
        boolean declined = result.resultCode == Activity.RESULT_CANCELED;
        boolean heldAfter = VpnService.prepare(context) == null;
        b.metric("result", declined ? "declined" : result.resultCode == Activity.RESULT_OK ? "granted" : "code " + result.resultCode)
                .metric("answer_ms", ms).metric("consent_held_after", heldAfter);
        b.key((declined ? "declined" : "granted") + " in " + ms + " ms");
        if (!declined || heldAfter) {
            return b.fail("VPN consent was granted: a VPN would start, but its tunnel would carry none of the apps' traffic");
        }
        return b.pass("iDroid declined VPN consent in " + ms + " ms, as a person who said no");
    }
}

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
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Errors;
import app.iemu.idroid.devicechecker.util.Shell;

/**
 * In host and null network mode (and when the mode is absent) VPN consent is declined: iDroid's applications reach the network through
 * the iPhone's own sockets, never the guest's routes, so a VPN's tunnel would
 * carry none of their traffic. VpnService.prepare hands out IDroidHost's
 * consent screen, which answers at once as a person who said no. Any other
 * screen waits for a person and is not opened, so automation never hangs.
 * <p>
 * In tproxy mode VPNs work and the screen asks "Allow VPN connection?": the
 * check then prompts the person to tap Allow. The prompt is answered with Skip
 * under automation, so the check ends at once as "Needs a person" and never
 * opens the screen. Android property ro.boot.kernarium.net_mode is read with
 * getprop; an app that SELinux keeps from it sees it as absent, which is host.
 */
public final class VpnConsentCheck extends Check {
    private static final String HOST_PACKAGE = "app.iemu.idroid.host";

    /** A decline faster than this did not wait for a person. */
    private static final long ASKED_MS = 1500;

    public VpnConsentCheck() {
        super("vpn_consent", Section.NETWORK, R.string.check_vpn_consent, R.string.check_vpn_consent_desc,
                Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        String mode = Shell.getprop("ro.boot.kernarium.net_mode");
        if (mode.isEmpty() || mode.startsWith("(")) mode = "host";
        b.metric("net_mode", mode);
        boolean tproxy = "tproxy".equals(mode);
        if (tproxy) {
            Answer ready = reporter.ask(Prompt.action(context.getString(R.string.vpn_prompt), R.string.answer_start).build());
            if (ready != Answer.YES) return b.skip("Skipped by the person");
        }
        reporter.progress(context.getString(R.string.vpn_progress));
        Intent consent = VpnService.prepare(context);
        if (consent == null) {
            b.key("consent held");
            // tproxy lets VPNs run, and Android remembers an Allow given before.
            if (tproxy) return b.pass("DeviceChecker already holds VPN consent from an earlier Allow: a VPN can be prepared in tproxy mode");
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
        if (tproxy) return judgeTproxy(context, b, result, ms);
        boolean declined = result.resultCode == Activity.RESULT_CANCELED;
        boolean heldAfter = VpnService.prepare(context) == null;
        b.metric("result", declined ? "declined" : result.resultCode == Activity.RESULT_OK ? "granted" : "code " + result.resultCode)
                .metric("answer_ms", ms).metric("consent_held_after", heldAfter);
        b.key((declined ? "declined" : "granted") + " in " + ms + " ms");
        if (!declined || heldAfter) {
            return b.fail("VPN consent was granted: a VPN would start, but its tunnel would carry none of the apps' traffic");
        }
        return b.pass("iDroid declined VPN consent in " + ms + " ms in " + mode + " mode, as a person who said no");
    }

    /** tproxy: the screen must have asked, and tapping Allow must leave consent held. */
    private static Result judgeTproxy(Context context, Result.Builder b, ActivityResult result, long ms) {
        boolean granted = result.resultCode == Activity.RESULT_OK;
        boolean heldAfter = VpnService.prepare(context) == null;
        b.metric("result", granted ? "granted" : result.resultCode == Activity.RESULT_CANCELED ? "declined" : "code " + result.resultCode)
                .metric("answer_ms", ms).metric("consent_held_after", heldAfter);
        b.key((granted ? "allowed" : "declined") + " in " + ms + " ms");
        if (granted && heldAfter) {
            return b.pass("The consent screen asked and the person allowed it after " + ms + " ms: a VPN can be prepared in tproxy mode");
        }
        if (!granted && ms < ASKED_MS) {
            return b.fail("In tproxy mode the consent screen declined in " + ms + " ms without asking the person");
        }
        if (!granted) return b.fail("VPN consent was not allowed after " + ms + " ms: the person tapped Don't allow or left the screen");
        return b.fail("The screen reported Allow but Android still asks for VPN consent");
    }
}

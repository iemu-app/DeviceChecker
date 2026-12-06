// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.Session;
import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.guide.BootState;
import app.iemu.idroid.devicechecker.guide.Guide;
import app.iemu.idroid.devicechecker.util.Probe;

import org.json.JSONObject;

/**
 * The checks of this build's test that need iDroid's network setting. Each
 * one looks at the boot first and skips when the boot does not have the
 * setting it tests; the guided run asks for a restart instead.
 */
public final class BuildModeChecks {
    private BuildModeChecks() {
    }

    private static String netModeName(String mode) {
        return "tproxy".equals(mode) ? "VPN compatible" : "null".equals(mode) ? "No network" : "Standard";
    }

    /** How long the boot DeviceChecker saw end took, on the kernel's clock. */
    public static final class BootTime extends Check {
        public BootTime() {
            super("build_boot", Section.BUILD, R.string.check_build_boot, R.string.check_build_boot_desc, Kind.AUTOMATIC);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
            Result.Builder b = Result.builder();
            Store store = Session.get(context).store();
            JSONObject boot = BootState.thisBoot(context, store);
            if (boot == null) {
                b.line("DeviceChecker records a boot's end only during a guided run; restart the virtual machine once.");
                return b.skip("No record of this boot's end");
            }
            double seconds = boot.optLong("completed_ms") / 1000.0;
            String mode = boot.optString("net_mode");
            b.metric("boot_completed_s", Math.round(seconds * 10) / 10.0).metric("net_mode", mode)
                    .metric("build", boot.optString("build"));
            b.key(String.format(java.util.Locale.ROOT, "%.1f s", seconds));
            return b.info(String.format(java.util.Locale.ROOT,
                    "Android finished starting %.1f s after its kernel started (%s network)",
                    seconds, netModeName(mode)));
        }
    }

    /** VPN compatible: the internet through Android's own network, and a VPN app on it. */
    public static final class VpnMode extends Check {
        public VpnMode() {
            super("build_vpn_mode", Section.BUILD, R.string.check_build_vpn_mode, R.string.check_build_vpn_mode_desc,
                    Kind.MANUAL);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
            Result.Builder b = Result.builder();
            String mode = BootState.netMode();
            b.metric("net_mode", mode);
            if (!"tproxy".equals(mode)) return b.skip("Needs the VPN compatible network setting; this boot is " + netModeName(mode));
            reporter.progress(context.getString(R.string.build_probe_progress));
            Probe.Answer probe = Probe.https(10_000);
            b.metric("https", probe.toString());
            Answer answer = reporter.ask(Prompt.question(context.getString(R.string.build_vpn_mode_question))
                    .hint(context.getString(R.string.build_vpn_mode_hint)).build());
            if (answer == Answer.NO) b.metric("note", Note.ask(reporter));
            if (!probe.reached()) {
                b.metric("answer", answer.name().toLowerCase(java.util.Locale.ROOT));
                return b.fail("DeviceChecker's own HTTPS request failed in VPN compatible mode: " + probe);
            }
            return answered(answer, b, "Web pages and VPN apps work in VPN compatible mode (" + probe + ")",
                    "Web pages or a VPN app failed in VPN compatible mode");
        }
    }

    /** vpn_consent's tproxy half: in VPN compatible mode Android asks the person. */
    public static final class VpnConsentInVpnMode extends Check {
        public VpnConsentInVpnMode() {
            super("build_vpn_consent_vpn", Section.BUILD, R.string.check_build_vpn_consent_vpn,
                    R.string.check_build_vpn_consent_vpn_desc, Kind.INTERACTIVE);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
            String mode = BootState.netMode();
            if (!"tproxy".equals(mode)) {
                return Result.builder().metric("net_mode", mode)
                        .skip("Needs the VPN compatible network setting; this boot is " + netModeName(mode));
            }
            return new VpnConsentCheck().run(context, reporter, signal);
        }
    }

    /** No network: nothing reaches the internet. */
    public static final class NoNetwork extends Check {
        public NoNetwork() {
            super("build_no_network", Section.BUILD, R.string.check_build_no_network,
                    R.string.check_build_no_network_desc, Kind.AUTOMATIC);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) {
            Result.Builder b = Result.builder();
            String mode = BootState.netMode();
            b.metric("net_mode", mode);
            if (!"null".equals(mode)) return b.skip("Needs the No network setting; this boot is " + netModeName(mode));
            reporter.progress(context.getString(R.string.build_probe_progress));
            Probe.Answer probe = Probe.https(5_000);
            b.metric("https", probe.toString());
            if (probe.status >= 0) return b.fail("An HTTPS request got an answer with No network: " + probe);
            return b.pass("Nothing reaches the internet with No network (" + probe.error + ")");
        }
    }

    /** Back to Standard: the internet again, as the person usually has it. */
    public static final class StandardAgain extends Check {
        public StandardAgain() {
            super("build_standard_again", Section.BUILD, R.string.check_build_standard_again,
                    R.string.check_build_standard_again_desc, Kind.AUTOMATIC);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) {
            Result.Builder b = Result.builder();
            String mode = BootState.netMode();
            b.metric("net_mode", mode).metric("guide", Guide.ROUND);
            if (!"host".equals(mode)) return b.skip("Needs the Standard network setting; this boot is " + netModeName(mode));
            reporter.progress(context.getString(R.string.build_probe_progress));
            Probe.Answer probe = Probe.https(10_000);
            b.metric("https", probe.toString());
            if (!probe.reached()) return b.fail("No internet after going back to Standard: " + probe);
            return b.pass("Back on Standard with the internet (" + probe + ")");
        }
    }
}

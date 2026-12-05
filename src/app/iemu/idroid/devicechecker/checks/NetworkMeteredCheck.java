// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.SystemSettings;

/**
 * Whether Android's network is metered as the iPhone's is. iDroid presents
 * one Wi-Fi network whatever the iPhone uses, and takes NOT_METERED away
 * while iOS's path is expensive or constrained: cellular, a personal hotspot,
 * Low Data Mode (the DHCP lease's ANDROID_METERED, or IDroidHost's
 * host_network_metered setting). The person says what the iPhone is on, and
 * Android's metered state must match it.
 */
public final class NetworkMeteredCheck extends Check {
    public NetworkMeteredCheck() {
        super("network_metered", Section.NETWORK, R.string.check_network_metered, R.string.check_network_metered_desc,
                Kind.INTERACTIVE);
    }

    /** The active network as Android shows it to an app. */
    private static final class State {
        boolean connected;
        String transports = "none";
        String iface = "none";
        boolean validated;
        boolean notMetered;
        boolean temporarilyNotMetered;
        boolean metered;
        int hostMetered;

        static State read(Context context, ConnectivityManager connectivity) {
            State s = new State();
            Network network = connectivity.getActiveNetwork();
            s.connected = network != null;
            s.metered = connectivity.isActiveNetworkMetered();
            s.hostMetered = SystemSettings.globalInt(context.getContentResolver(), NetworkCheck.HOST_METERED, -1);
            if (network == null) return s;
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
            if (caps != null) {
                s.transports = NetworkCheck.transports(caps);
                s.validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                s.notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                s.temporarilyNotMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED);
            }
            LinkProperties link = connectivity.getLinkProperties(network);
            if (link != null) s.iface = String.valueOf(link.getInterfaceName());
            return s;
        }

        void record(Result.Builder b) {
            b.metric("connected", connected).metric("transports", transports).metric("interface", iface)
                    .metric("validated", validated).metric("not_metered_capability", notMetered)
                    .metric("temporarily_not_metered", temporarilyNotMetered).metric("metered", metered)
                    .metric("host_network_metered", hostMetered < 0 ? "not set" : String.valueOf(hostMetered));
        }

        @Override
        public String toString() {
            if (!connected) return "no active network";
            return transports + " on " + iface + ", metered " + Fmt.yesNo(metered) + ", validated " + Fmt.yesNo(validated)
                    + (hostMetered < 0 ? "" : ", host says metered " + Fmt.yesNo(hostMetered != 0));
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        State before = State.read(context, connectivity);
        b.line("Before the questions: " + before);
        Answer path = reporter.ask(Prompt.question(context.getString(R.string.metered_question))
                .yes(R.string.answer_wifi).no(R.string.answer_cellular).build());
        if (path == Answer.SKIP) {
            before.record(b);
            return b.skip("Skipped by the person");
        }
        boolean cellular = path == Answer.NO;
        Answer special = cellular ? null
                : reporter.ask(Prompt.question(context.getString(R.string.metered_hotspot_question)).build());
        // Read again: the person may have opened Control Center or changed the network meanwhile.
        State now = State.read(context, connectivity);
        now.record(b);
        b.line("After the questions: " + now);
        String where = cellular ? "cellular" : special == Answer.YES ? "a personal hotspot or Low Data Mode Wi-Fi" : "Wi-Fi";
        b.metric("iphone_network", cellular ? "cellular" : special == Answer.YES ? "Wi-Fi, hotspot or Low Data Mode"
                : special == Answer.NO ? "Wi-Fi" : "Wi-Fi (hotspot or Low Data Mode not answered)");
        if (!now.connected) {
            b.key("no network");
            return b.fail("No active network");
        }
        boolean expected = cellular || special == Answer.YES;
        b.metric("metered_expected", expected);
        if (now.hostMetered == 1 && !now.metered) b.line("The host says metered, but the network is not.");
        b.key((cellular ? "cellular" : "Wi-Fi") + " · metered " + Fmt.yesNo(now.metered));
        String state = now.metered ? "metered" : "not metered";
        if (now.metered != expected) {
            if (!cellular && special != Answer.NO && now.metered) {
                return b.warn("The iPhone is on Wi-Fi and Android's network is metered, which is right only for a "
                        + "personal hotspot or Low Data Mode (not answered)");
            }
            return b.fail("The iPhone is on " + where + ", but Android's network is " + state);
        }
        String summary = "The iPhone is on " + where + ", and Android's network is " + state;
        if (!now.validated) return b.warn(summary + ", but Android has not validated it");
        return b.pass(summary);
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.Session;
import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.SystemSettings;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * The network Android sees: transports, metered and validated state, an
 * uncached DNS lookup and an HTTPS request. iDroid presents one Wi-Fi network
 * on wlan0 whatever the iPhone uses, validated as soon as it connects and
 * metered while iOS's path is expensive or constrained (cellular, a personal
 * hotspot, Low Data Mode), so nothing here depends on an SSID, a supplicant
 * or scan results; a network that works but is not validated is a warning.
 * The person may switch the iPhone's network and run it again; every run is
 * kept for the report. iDroid mirrors the iPhone's network, so a run also
 * records whether the name server is the host's, the host's metered setting,
 * whether the address changed since the previous run (a hash, never the
 * address) and which other interfaces of the iPhone the guest lists.
 */
public final class NetworkCheck extends Check {
    private static final String HOST = "connectivitycheck.gstatic.com";
    private static final String URL = "https://" + HOST + "/generate_204";
    private static final int TIMEOUT_MS = 10_000;
    /** The address the host's sockets answer DNS on. */
    private static final String HOST_NAME_SERVER = "10.255.255.254";
    /** Settings.Global, written by IDroidHost from the device's network state: 1 metered, 0 not. */
    static final String HOST_METERED = "host_network_metered";

    public NetworkCheck() {
        super("network", Section.NETWORK, R.string.check_network, R.string.check_network_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Store store = Session.get(context).store();
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        JSONObject last;
        Answer answer;
        int runs = 0;
        do {
            reporter.progress(context.getString(R.string.network_progress));
            last = measure(connectivity, context.getContentResolver(), signal);
            List<JSONObject> before = store.records(Store.NETWORK_RUNS);
            if (!before.isEmpty() && last.has("address_hash")) {
                last.put("address_changed", !last.optString("address_hash").equals(
                        before.get(before.size() - 1).optString("address_hash")));
            }
            store.addRecord(Store.NETWORK_RUNS, last, 10);
            runs++;
            PromptHandle prompt = reporter.show(Prompt.question(context.getString(R.string.network_again_prompt))
                    .yes(0).no(0).again(R.string.answer_run_again).skip(R.string.answer_done).build());
            while ((answer = prompt.await(1000)) == null) {
                Network network = connectivity.getActiveNetwork();
                NetworkCapabilities caps = network == null ? null : connectivity.getNetworkCapabilities(network);
                prompt.setLive(context.getString(R.string.network_live, caps == null ? "—" : transports(caps),
                        context.getString(connectivity.isActiveNetworkMetered() ? R.string.value_yes : R.string.value_no)));
            }
        } while (answer == Answer.AGAIN && runs < 10);

        Result.Builder b = Result.builder();
        List<JSONObject> history = store.records(Store.NETWORK_RUNS);
        b.line("Runs, oldest first (kept across runs of this check):");
        for (JSONObject run : history) b.line(describe(run));
        for (java.util.Iterator<String> it = last.keys(); it.hasNext(); ) {
            String key = it.next();
            b.metric(key, last.get(key));
        }
        b.metric("runs_kept", history.size());
        int status = last.optInt("https_status", -1);
        b.key(last.optString("transports") + " · " + (status == 204 ? last.optLong("https_ms") + " ms" : "no 204")
                + " · metered " + Fmt.yesNo(last.optBoolean("metered")));
        if (!last.optBoolean("connected")) return b.fail("No active network");
        String summary = describe(last);
        if (status != 204) return b.fail(summary);
        if (!last.optBoolean("validated")) return b.warn("Not validated by Android although HTTPS works: " + summary);
        return b.pass(summary);
    }

    /** One run: the active network's state, a DNS lookup and two HTTPS requests. */
    private static JSONObject measure(ConnectivityManager connectivity, android.content.ContentResolver resolver,
                                      CancellationSignal signal) throws Exception {
        JSONObject run = new JSONObject();
        run.put("time", java.time.ZonedDateTime.now().withNano(0).toString());
        Network network = connectivity.getActiveNetwork();
        run.put("connected", network != null);
        if (network == null) return run;
        NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
        if (caps != null) {
            run.put("transports", transports(caps));
            run.put("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
            run.put("not_metered_capability", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            run.put("temporarily_not_metered", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED));
            run.put("downstream_kbps", caps.getLinkDownstreamBandwidthKbps());
            run.put("upstream_kbps", caps.getLinkUpstreamBandwidthKbps());
        }
        run.put("metered", connectivity.isActiveNetworkMetered());
        int hostMetered = SystemSettings.globalInt(resolver, HOST_METERED, -1);
        if (hostMetered >= 0) run.put("host_network_metered", hostMetered);
        LinkProperties link = connectivity.getLinkProperties(network);
        if (link != null) {
            boolean v4 = false;
            boolean v6 = false;
            for (android.net.LinkAddress address : link.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address) v4 = true;
                if (address.getAddress() instanceof Inet6Address) v6 = true;
            }
            // Families only: addresses stay out of the report.
            run.put("interface", String.valueOf(link.getInterfaceName()));
            run.put("ipv4", v4).put("ipv6", v6).put("dns_servers", link.getDnsServers().size())
                    .put("private_dns", link.isPrivateDnsActive()).put("mtu", link.getMtu());
            boolean hostNameServer = false;
            for (InetAddress server : link.getDnsServers())
                hostNameServer |= HOST_NAME_SERVER.equals(server.getHostAddress());
            run.put("host_name_server", hostNameServer);
            for (android.net.LinkAddress address : link.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address) {
                    run.put("address_hash", app.iemu.idroid.devicechecker.util.Hashes.sha256(
                            address.getAddress().getAddress()).substring(0, 12));
                    break;
                }
            }
        }
        run.put("other_interfaces", otherInterfaces(link == null ? null : link.getInterfaceName()));

        // DNS without the resolver's cache, so the time is a real lookup.
        final CompletableFuture<List<InetAddress>> answer = new CompletableFuture<>();
        final CancellationSignal lookupCancel = new CancellationSignal();
        long dnsStart = SystemClock.elapsedRealtime();
        resolver().query(network, HOST, DnsResolver.FLAG_NO_CACHE_LOOKUP, new Executor() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        }, lookupCancel, new DnsResolver.Callback<List<InetAddress>>() {
            @Override
            public void onAnswer(List<InetAddress> addresses, int rcode) {
                answer.complete(addresses);
            }

            @Override
            public void onError(DnsResolver.DnsException error) {
                answer.completeExceptionally(error);
            }
        });
        try {
            List<InetAddress> addresses = answer.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            run.put("dns_ms", SystemClock.elapsedRealtime() - dnsStart).put("dns_addresses", addresses.size());
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            lookupCancel.cancel();
            run.put("dns_error", String.valueOf(e.getCause() != null ? e.getCause() : e));
        }

        // HTTPS twice: the first pays for the TLS handshake, the second may reuse the connection.
        for (int i = 0; i < 2; i++) {
            if (signal.isCanceled()) break;
            long start = SystemClock.elapsedRealtime();
            HttpURLConnection connection = (HttpURLConnection) network.openConnection(new URL(URL));
            try {
                connection.setConnectTimeout(TIMEOUT_MS);
                connection.setReadTimeout(TIMEOUT_MS);
                connection.setUseCaches(false);
                connection.setInstanceFollowRedirects(false);
                int code = connection.getResponseCode();
                long ms = SystemClock.elapsedRealtime() - start;
                if (i == 0) run.put("https_status", code).put("https_ms", ms);
                else run.put("https_again_ms", ms);
            } catch (java.io.IOException e) {
                if (i == 0) run.put("https_status", -1).put("https_error", e.getClass().getSimpleName() + ": " + e.getMessage());
                break;
            } finally {
                connection.disconnect();
            }
        }
        return run;
    }

    /**
     * The resolver. Its replacement, new DnsResolver(Context, Looper), is a
     * flagged API of the Connectivity module that not every Android 17 build has.
     */
    @SuppressWarnings("deprecation")
    private static DnsResolver resolver() {
        return DnsResolver.getInstance();
    }

    /**
     * The names of the interfaces that are up with an address beyond link-local, other than loopback
     * and the active one: the iPhone's other interfaces, which the guest mirrors with their addresses.
     * Android's own (dummy0 and the tunnels) have none.
     */
    private static String otherInterfaces(String active) {
        List<String> names = new ArrayList<>();
        try {
            java.util.Enumeration<java.net.NetworkInterface> all = java.net.NetworkInterface.getNetworkInterfaces();
            while (all != null && all.hasMoreElements()) {
                java.net.NetworkInterface i = all.nextElement();
                if (!i.isUp() || i.isLoopback() || i.getName().equals(active)) continue;
                for (java.net.InterfaceAddress address : i.getInterfaceAddresses()) {
                    if (!address.getAddress().isLinkLocalAddress()) {
                        names.add(i.getName());
                        break;
                    }
                }
            }
        } catch (java.net.SocketException e) {
            return "unreadable: " + e.getMessage();
        }
        java.util.Collections.sort(names);
        return names.isEmpty() ? "none" : String.join(" ", names);
    }

    private static String describe(JSONObject run) {
        if (!run.optBoolean("connected")) return run.optString("time") + ": no active network";
        StringBuilder text = new StringBuilder(run.optString("time")).append(": ").append(run.optString("transports"));
        text.append(", metered ").append(Fmt.yesNo(run.optBoolean("metered")));
        text.append(", validated ").append(Fmt.yesNo(run.optBoolean("validated")));
        if (run.has("host_network_metered"))
            text.append(", host says metered ").append(Fmt.yesNo(run.optInt("host_network_metered") != 0));
        if (run.has("host_name_server"))
            text.append(", host DNS ").append(Fmt.yesNo(run.optBoolean("host_name_server")));
        if (run.has("address_changed"))
            text.append(", address changed ").append(Fmt.yesNo(run.optBoolean("address_changed")));
        if (run.has("other_interfaces")) text.append(", other interfaces: ").append(run.optString("other_interfaces"));
        if (run.has("dns_ms")) text.append(", DNS ").append(run.optLong("dns_ms")).append(" ms");
        else text.append(", DNS failed (").append(run.optString("dns_error")).append(')');
        int status = run.optInt("https_status", -1);
        if (status > 0) {
            text.append(", HTTPS ").append(status).append(" in ").append(run.optLong("https_ms")).append(" ms");
            if (run.has("https_again_ms")) text.append(" (again ").append(run.optLong("https_again_ms")).append(" ms)");
        } else {
            text.append(", HTTPS failed (").append(run.optString("https_error")).append(')');
        }
        return text.toString();
    }

    static String transports(NetworkCapabilities caps) {
        List<String> names = new ArrayList<>();
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) names.add("Wi-Fi");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) names.add("cellular");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) names.add("Ethernet");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) names.add("VPN");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) names.add("Bluetooth");
        return names.isEmpty() ? "other" : String.join("+", names);
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * A listener on 0.0.0.0 that another device on the iPhone's network opens.
 * iDroid's sockets are the iPhone's own, and a listener there takes the
 * network's connections without the Local Network permission (listening needs
 * none), so the page should open. A launch with ADB over TCP keeps listeners
 * on loopback and fails this check by design.
 */
public final class LanListenerCheck extends Check {
    private static final int WAIT_MS = 180_000;

    public LanListenerCheck() {
        super("lan_listener", Section.NETWORK, R.string.check_lan_listener, R.string.check_lan_listener_desc,
                Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Inet4Address own = activeAddress(context.getSystemService(ConnectivityManager.class));
        if (own == null) return b.fail("No IPv4 address on the active network");
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[4]), 0));
            server.setSoTimeout(1000);
            // The address is shown on the screen only; the report keeps no address.
            String url = "http://" + own.getHostAddress() + ":" + server.getLocalPort() + "/";
            PromptHandle prompt = reporter.show(
                    Prompt.waiting(context.getString(R.string.lan_listener_prompt, url)).build());
            long end = SystemClock.uptimeMillis() + WAIT_MS;
            int fromThisDevice = 0;
            Socket client = null;
            while (client == null && prompt.answer() == null && !signal.isCanceled()
                    && SystemClock.uptimeMillis() < end) {
                try {
                    client = server.accept();
                } catch (SocketTimeoutException e) {
                    continue;
                }
                InetAddress peer = client.getInetAddress();
                // This device opening its own page proves nothing about the network.
                if (peer.isLoopbackAddress() || peer.equals(own)) {
                    reply(client, R.string.lan_listener_page_self, context);
                    client.close();
                    client = null;
                    fromThisDevice++;
                }
            }
            b.metric("connections_from_this_device", fromThisDevice);
            if (client == null) {
                if (prompt.answer() != null || signal.isCanceled()) return b.skip("Skipped by the person");
                prompt.complete(Answer.EVENT);
                return b.fail("No device on the network connected within " + WAIT_MS / 1000 + " s");
            }
            try (Socket connection = client) {
                b.metric("peer_family", connection.getInetAddress() instanceof Inet6Address ? "IPv6" : "IPv4");
                reply(connection, R.string.lan_listener_page, context);
            }
            prompt.complete(Answer.EVENT);
            return b.pass("A device on the network reached a listener on 0.0.0.0");
        }
    }

    private static Inet4Address activeAddress(ConnectivityManager connectivity) {
        Network network = connectivity.getActiveNetwork();
        LinkProperties link = network == null ? null : connectivity.getLinkProperties(network);
        if (link == null) return null;
        for (LinkAddress address : link.getLinkAddresses())
            if (address.getAddress() instanceof Inet4Address) return (Inet4Address) address.getAddress();
        return null;
    }

    /** Answers one HTTP request with a short page. */
    private static void reply(Socket socket, int page, Context context) {
        try {
            socket.setSoTimeout(3000);
            try {
                socket.getInputStream().read(new byte[2048]);
            } catch (IOException ignored) {
                // A client that sends nothing still gets the page.
            }
            byte[] body = (context.getString(page) + "\n").getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.0 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        } catch (IOException ignored) {
            // The verdict is the connection, not the page.
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.os.SystemClock;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/** One HTTPS request to the address Android itself uses to see that a network reaches the internet. */
public final class Probe {
    public static final String URL_204 = "https://connectivitycheck.gstatic.com/generate_204";

    /** What the request got: the HTTP status (or -1 and the error) and how long it took. */
    public static final class Answer {
        public final int status;
        public final long ms;
        public final String error;

        Answer(int status, long ms, String error) {
            this.status = status;
            this.ms = ms;
            this.error = error;
        }

        public boolean reached() {
            return status == 204;
        }

        @Override
        public String toString() {
            return status >= 0 ? "HTTP " + status + " in " + ms + " ms" : error + " after " + ms + " ms";
        }
    }

    private Probe() {
    }

    public static Answer https(int timeoutMs) {
        long start = SystemClock.elapsedRealtime();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(URL_204).openConnection();
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setUseCaches(false);
            int status = connection.getResponseCode();
            return new Answer(status, SystemClock.elapsedRealtime() - start, null);
        } catch (IOException e) {
            return new Answer(-1, SystemClock.elapsedRealtime() - start, e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}

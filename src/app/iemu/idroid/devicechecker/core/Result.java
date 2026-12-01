// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A check's verdict: the status, a one-line summary, the key metric shown in
 * the list and the report's table, every measured value, and free-form
 * details. Everything in it is English, because it goes into the report.
 */
public final class Result {
    public final Status status;
    public final String summary;
    /** The value the list and the summary table show, such as "512 MB/s"; may be null. */
    public final String key;
    /** Values by name, in the order they were measured: String, Number or Boolean. */
    public final Map<String, Object> metrics;
    public final String details;
    public final long durationMs;
    /** Wall-clock time the check ended, in milliseconds since the epoch. */
    public final long finishedAt;

    private Result(Status status, String summary, String key, Map<String, Object> metrics, String details,
                   long durationMs, long finishedAt) {
        this.status = status;
        this.summary = summary;
        this.key = key;
        this.metrics = Collections.unmodifiableMap(metrics);
        this.details = details;
        this.durationMs = durationMs;
        this.finishedAt = finishedAt;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Result withTiming(long durationMs, long finishedAt) {
        return new Result(status, summary, key, new LinkedHashMap<>(metrics), details, durationMs, finishedAt);
    }

    /** The same result with another summary and one more details line. */
    public Result withSummary(String summary, String line) {
        String text = details.isEmpty() ? line : details + "\n" + line;
        return new Result(status, summary, key, new LinkedHashMap<>(metrics), text, durationMs, finishedAt);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("status", status.name());
        json.put("summary", summary);
        if (key != null) json.put("key", key);
        JSONObject values = new JSONObject();
        for (Map.Entry<String, Object> e : metrics.entrySet()) values.put(e.getKey(), e.getValue());
        json.put("metrics", values);
        json.put("details", details);
        json.put("durationMs", durationMs);
        json.put("finishedAt", finishedAt);
        return json;
    }

    public static Result fromJson(JSONObject json) throws JSONException {
        Map<String, Object> metrics = new LinkedHashMap<>();
        JSONObject values = json.optJSONObject("metrics");
        if (values != null) {
            for (Iterator<String> it = values.keys(); it.hasNext(); ) {
                String name = it.next();
                metrics.put(name, values.get(name));
            }
        }
        return new Result(Status.valueOf(json.getString("status")), json.optString("summary"),
                json.has("key") ? json.getString("key") : null, metrics, json.optString("details"),
                json.optLong("durationMs"), json.optLong("finishedAt"));
    }

    public static final class Builder {
        private final Map<String, Object> mMetrics = new LinkedHashMap<>();
        private final StringBuilder mDetails = new StringBuilder();
        private String mKey;

        private Builder() {
        }

        /** Records a value. Doubles keep at most three decimals, so the report stays readable. */
        public Builder metric(String name, Object value) {
            if (value instanceof Double || value instanceof Float) {
                double d = ((Number) value).doubleValue();
                value = Double.isNaN(d) || Double.isInfinite(d) ? String.valueOf(d) : Math.round(d * 1000) / 1000.0;
            } else if (value != null && !(value instanceof Number) && !(value instanceof Boolean)) {
                value = String.valueOf(value);
            }
            mMetrics.put(name, value == null ? "null" : value);
            return this;
        }

        public Builder key(String text) {
            mKey = text;
            return this;
        }

        public Builder line(String text) {
            mDetails.append(text).append('\n');
            return this;
        }

        /** A formatted details line, always with Locale.ROOT so numbers read the same in every report. */
        public Builder line(String format, Object... args) {
            return line(String.format(Locale.ROOT, format, args));
        }

        public Object get(String name) {
            return mMetrics.get(name);
        }

        public Result status(Status status, String summary) {
            String details = mDetails.toString();
            while (details.endsWith("\n")) details = details.substring(0, details.length() - 1);
            return new Result(status, summary, mKey, mMetrics, details, 0, 0);
        }

        public Result pass(String summary) {
            return status(Status.PASS, summary);
        }

        public Result warn(String summary) {
            return status(Status.WARN, summary);
        }

        public Result fail(String summary) {
            return status(Status.FAIL, summary);
        }

        public Result skip(String summary) {
            return status(Status.SKIP, summary);
        }

        public Result info(String summary) {
            return status(Status.INFO, summary);
        }
    }
}

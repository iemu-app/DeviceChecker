// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.report;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;

import app.iemu.idroid.devicechecker.Session;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Status;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Shell;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the report from every check's last result. It is always English: it
 * is for the developer, whatever language the device uses. Problems come
 * first, then the summary table, then each check's details.
 */
public final class ReportBuilder {
    public static final String BUILD_CONFIG = "/product/etc/idroid/build-config.txt";
    public static final String REVISION = "/product/etc/idroid/revision.txt";

    private ReportBuilder() {
    }

    /** {passed or info, warnings, failed, skipped, not run}. */
    public static int[] counts(List<Session.Entry> entries) {
        int[] counts = new int[5];
        for (Session.Entry entry : entries) {
            Result result = entry.result;
            Status status = result == null ? Status.NOT_RUN : result.status;
            switch (status) {
                case PASS:
                case INFO: counts[0]++; break;
                case WARN: counts[1]++; break;
                case FAIL: counts[2]++; break;
                case SKIP: counts[3]++; break;
                default: counts[4]++; break;
            }
        }
        return counts;
    }

    /** The details of one check as plain text, for the list's long-press dialog. */
    public static String details(Context context, Session.Entry entry) {
        Result result = entry.result;
        if (result == null) return english(context).getString(app.iemu.idroid.devicechecker.R.string.details_none);
        StringBuilder text = new StringBuilder();
        text.append(result.status.report).append(": ").append(result.summary).append("\n\n");
        for (Map.Entry<String, Object> metric : result.metrics.entrySet()) {
            text.append(metric.getKey()).append(" = ").append(metric.getValue()).append('\n');
        }
        if (!result.details.isEmpty()) text.append('\n').append(result.details).append('\n');
        text.append('\n').append(Fmt.duration(result.durationMs)).append(" · ").append(time(result.finishedAt));
        return text.toString();
    }

    public static Report build(Context context, List<Session.Entry> entries) throws JSONException {
        Context english = english(context);
        ZonedDateTime now = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        String name = "report-" + now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT));
        String version = appVersion(context);
        String buildConfig = Shell.read(BUILD_CONFIG, 64 * 1024);
        String revision = Shell.read(REVISION, 4096);
        int[] counts = counts(entries);
        String countsText = String.format(Locale.ROOT, "%d passed or info, %d warnings, %d failed, %d skipped, %d not run",
                counts[0], counts[1], counts[2], counts[3], counts[4]);

        StringBuilder md = new StringBuilder();
        md.append("# DeviceChecker report\n\n");
        md.append("| | |\n|---|---|\n");
        row(md, "App", "DeviceChecker " + version);
        row(md, "Time", now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + " (" + now.getZone().getId() + ")");
        row(md, "Device", Build.MANUFACTURER + " " + Build.MODEL + " (brand " + Build.BRAND + ", device " + Build.DEVICE + ")");
        row(md, "Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), " + Build.TYPE
                + ", security patch " + Build.VERSION.SECURITY_PATCH);
        row(md, "Fingerprint", "`" + Build.FINGERPRINT + "`");
        row(md, "Kernel", String.valueOf(System.getProperty("os.version")));
        row(md, "iDroid revision", revision == null ? "(not readable)" : revision.trim());
        row(md, "Results", countsText);
        md.append("\nBuild config (`").append(BUILD_CONFIG).append("`):\n\n");
        fence(md, buildConfig == null ? "(not readable)" : buildConfig.trim());

        md.append("\n## Problems\n\n");
        int problems = 0;
        StringBuilder issueProblems = new StringBuilder();
        for (Session.Entry entry : entries) {
            Result result = entry.result;
            if (result == null || !result.status.isProblem()) continue;
            problems++;
            String line = "**" + result.status.report + "** " + english.getString(entry.check.title())
                    + " (`" + entry.check.id() + "`): " + result.summary;
            md.append("- ").append(line).append('\n');
            if (problems <= 15) issueProblems.append("- ").append(line).append('\n');
        }
        if (problems == 0) md.append("None.\n");

        md.append("\n## Summary\n\n| # | Section | Check | Status | Key metric | Duration |\n|---|---|---|---|---|---|\n");
        int number = 0;
        for (Session.Entry entry : entries) {
            number++;
            Result result = entry.result;
            md.append("| ").append(number).append(" | ").append(cell(entry.check.section().report)).append(" | ")
                    .append(cell(english.getString(entry.check.title()))).append(" (`").append(entry.check.id()).append("`) | ")
                    .append(result == null ? Status.NOT_RUN.report : "**" + result.status.report + "**").append(" | ")
                    .append(result == null || result.key == null ? "" : cell(result.key)).append(" | ")
                    .append(result == null ? "" : Fmt.duration(result.durationMs)).append(" |\n");
        }

        md.append("\n## Details\n");
        number = 0;
        for (Session.Entry entry : entries) {
            number++;
            Result result = entry.result;
            md.append("\n### ").append(number).append(". ").append(english.getString(entry.check.title()))
                    .append(" (`").append(entry.check.id()).append("`): ")
                    .append(result == null ? Status.NOT_RUN.report : result.status.report).append("\n\n");
            md.append('_').append(english.getString(entry.check.description())).append("_\n\n");
            if (result == null) continue;
            md.append(result.summary).append("\n\n");
            if (!result.metrics.isEmpty()) {
                md.append("| Metric | Value |\n|---|---|\n");
                for (Map.Entry<String, Object> metric : result.metrics.entrySet()) {
                    md.append("| ").append(cell(metric.getKey())).append(" | ").append(cell(String.valueOf(metric.getValue()))).append(" |\n");
                }
                md.append('\n');
            }
            if (!result.details.isEmpty()) {
                fence(md, result.details);
                md.append('\n');
            }
            md.append("Duration ").append(Fmt.duration(result.durationMs)).append(", finished ").append(time(result.finishedAt)).append(".\n");
        }

        JSONObject json = new JSONObject();
        json.put("format", 1);
        json.put("app", new JSONObject().put("name", "DeviceChecker").put("version", version).put("package", context.getPackageName()));
        json.put("time", now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        json.put("timeZone", now.getZone().getId());
        json.put("device", new JSONObject().put("manufacturer", Build.MANUFACTURER).put("brand", Build.BRAND)
                .put("model", Build.MODEL).put("device", Build.DEVICE).put("fingerprint", Build.FINGERPRINT)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("type", Build.TYPE)
                .put("kernel", String.valueOf(System.getProperty("os.version"))));
        json.put("buildConfig", buildConfig == null ? JSONObject.NULL : buildConfig);
        json.put("revision", revision == null ? JSONObject.NULL : revision.trim());
        json.put("counts", new JSONObject().put("passOrInfo", counts[0]).put("warn", counts[1]).put("fail", counts[2])
                .put("skip", counts[3]).put("notRun", counts[4]));
        JSONArray problemIds = new JSONArray();
        JSONArray checks = new JSONArray();
        for (Session.Entry entry : entries) {
            Result result = entry.result;
            JSONObject check = new JSONObject();
            check.put("id", entry.check.id());
            check.put("section", entry.check.section().report);
            check.put("title", english.getString(entry.check.title()));
            check.put("manual", entry.check.manual());
            check.put("kind", entry.check.kind().name().toLowerCase(Locale.ROOT));
            if (result == null) {
                check.put("status", Status.NOT_RUN.name());
            } else {
                JSONObject saved = result.toJson();
                for (java.util.Iterator<String> it = saved.keys(); it.hasNext(); ) {
                    String key = it.next();
                    check.put(key, saved.get(key));
                }
                if (result.status.isProblem()) problemIds.put(entry.check.id());
            }
            checks.put(check);
        }
        json.put("problems", problemIds);
        json.put("checks", checks);

        String title = "DeviceChecker: " + Build.MODEL + ", " + (problems == 0 ? "no problems" : problems + " problem" + (problems == 1 ? "" : "s"));
        StringBuilder body = new StringBuilder();
        body.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ")
                .append(Build.VERSION.RELEASE).append('\n');
        body.append("iDroid revision: ").append(revision == null ? "unknown" : revision.trim()).append('\n');
        body.append("DeviceChecker ").append(version).append(", ").append(now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)).append('\n');
        body.append("Results: ").append(countsText).append("\n\n");
        if (problems > 0) body.append("Problems:\n").append(issueProblems).append(problems > 15 ? "- …\n" : "").append('\n');
        body.append("The full report is on the clipboard: paste it below this line.\n\n");
        return new Report(name, md.toString(), json.toString(2), title, body.toString());
    }

    static String appVersion(Context context) {
        try {
            PackageInfo info = Build.VERSION.SDK_INT >= 33
                    ? context.getPackageManager().getPackageInfo(context.getPackageName(), PackageManager.PackageInfoFlags.of(0))
                    : legacyPackageInfo(context);
            return info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "unknown";
        }
    }

    @SuppressWarnings("deprecation")
    private static PackageInfo legacyPackageInfo(Context context) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
    }

    /** The app's resources in English, the language of the report. */
    public static Context english(Context context) {
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.setLocale(Locale.ENGLISH);
        return context.createConfigurationContext(configuration);
    }

    private static String time(long millis) {
        if (millis <= 0) return "unknown";
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault()).truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static void row(StringBuilder md, String name, String value) {
        md.append("| ").append(name).append(" | ").append(cell(value)).append(" |\n");
    }

    private static String cell(String text) {
        return text.replace("\\", "\\\\").replace("|", "\\|").replace("\r", "").replace("\n", "<br>");
    }

    /** A fenced block long enough not to be closed by any fence inside the text. */
    private static void fence(StringBuilder md, String text) {
        String fence = "```";
        while (text.contains(fence)) fence += "`";
        md.append(fence).append("text\n").append(text).append('\n').append(fence).append('\n');
    }
}

// SPDX-License-Identifier: Apache-2.0
package org.idroid.devicechecker.report;

import android.content.Context;
import android.net.Uri;

import org.idroid.devicechecker.util.MediaFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Saves a report into the shared Download/DeviceChecker folder, which on
 * iDroid is a folder of the iOS app: the person finds the report in the iOS
 * Files app as well.
 */
public final class ReportFiles {
    /** Where the two files went. */
    public static final class Saved {
        public final Uri markdown;
        public final Uri json;
        public final String markdownName;
        public final String jsonName;

        Saved(Uri markdown, Uri json, String markdownName, String jsonName) {
            this.markdown = markdown;
            this.json = json;
            this.markdownName = markdownName;
            this.jsonName = jsonName;
        }
    }

    private ReportFiles() {
    }

    public static Saved save(Context context, Report report) throws IOException {
        Uri md = MediaFiles.insert(context, MediaFiles.downloads(), MediaFiles.DOWNLOAD_DIR, report.name + ".md",
                "text/markdown", report.markdown.getBytes(StandardCharsets.UTF_8));
        Uri json = MediaFiles.insert(context, MediaFiles.downloads(), MediaFiles.DOWNLOAD_DIR, report.name + ".json",
                "application/json", report.json.getBytes(StandardCharsets.UTF_8));
        String mdName = MediaFiles.displayName(context, md);
        String jsonName = MediaFiles.displayName(context, json);
        return new Saved(md, json, mdName == null ? report.name + ".md" : mdName,
                jsonName == null ? report.name + ".json" : jsonName);
    }
}

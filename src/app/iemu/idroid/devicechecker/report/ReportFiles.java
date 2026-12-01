// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.report;

import android.content.Context;
import android.net.Uri;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import app.iemu.idroid.devicechecker.util.MediaFiles;

import java.io.File;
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
        /** The .md file's path on the device, such as /storage/emulated/0/Download/DeviceChecker/…, for adb. */
        public final String markdownPath;

        Saved(Uri markdown, Uri json, String markdownName, String jsonName, String markdownPath) {
            this.markdown = markdown;
            this.json = json;
            this.markdownName = markdownName;
            this.jsonName = jsonName;
            this.markdownPath = markdownPath;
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
        mdName = mdName == null ? report.name + ".md" : mdName;
        return new Saved(md, json, mdName, jsonName == null ? report.name + ".json" : jsonName, path(context, md, mdName));
    }

    /** The volume's directory joined with the relative path; relative alone when the volume is unknown. */
    private static String path(Context context, Uri uri, String name) {
        String relative = MediaFiles.DOWNLOAD_DIR + name;
        try {
            StorageVolume volume = context.getSystemService(StorageManager.class).getStorageVolume(uri);
            File directory = volume.getDirectory();
            return directory == null ? relative : new File(directory, relative).getPath();
        } catch (RuntimeException e) {
            return relative;
        }
    }
}

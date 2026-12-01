// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.MediaFiles;
import app.iemu.idroid.devicechecker.util.Tokens;

import java.nio.charset.StandardCharsets;

/**
 * Android's shared storage is a folder of iDroid Emu in the iOS Files app:
 * a text file saved to Download/DeviceChecker must show up there.
 */
public final class FilesCheck extends Check {
    public FilesCheck() {
        super("files", Section.IOS, R.string.check_files, R.string.check_files_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        String name = "files-check-" + Tokens.token(4) + ".txt";
        String text = "Written by DeviceChecker on " + Build.MODEL + " at " + java.time.ZonedDateTime.now() + ".\n";
        Uri uri = MediaFiles.insert(context, MediaFiles.downloads(), MediaFiles.DOWNLOAD_DIR, name, "text/plain",
                text.getBytes(StandardCharsets.UTF_8));
        String actual = MediaFiles.displayName(context, uri);
        b.metric("file", MediaFiles.DOWNLOAD_DIR + (actual == null ? name : actual));
        try {
            Answer answer = reporter.ask(Prompt.question(context.getString(R.string.files_prompt, actual == null ? name : actual)).build());
            return answered(answer, b, "The file showed up in the iOS Files app", "The file did not show up in the iOS Files app");
        } finally {
            MediaFiles.delete(context, uri);
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.net.Uri;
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
import app.iemu.idroid.devicechecker.util.MediaFiles;
import app.iemu.idroid.devicechecker.util.Tokens;

import java.nio.charset.StandardCharsets;

/**
 * The other direction of the shared storage: a file deleted in the iOS Files
 * app must leave Android's media index too. iDroid Emu tells the guest what
 * changed (the host services' media.scan) and MediaProvider rescans it.
 */
public final class MediaScanCheck extends Check {
    /** How long after the file is gone the index may take: the guest waits out darwinfs's revalidation first. */
    private static final long INDEX_WAIT_MS = 30_000;

    public MediaScanCheck() {
        super("media_scan", Section.IOS, R.string.check_media_scan, R.string.check_media_scan_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        String name = "delete-me-" + Tokens.token(4) + ".txt";
        Uri uri = MediaFiles.insert(context, MediaFiles.downloads(), MediaFiles.DOWNLOAD_DIR, name, "text/plain",
                "DeviceChecker: delete this file in the iOS Files app.\n".getBytes(StandardCharsets.UTF_8));
        String actual = MediaFiles.displayName(context, uri);
        if (actual != null) name = actual;
        b.metric("file", MediaFiles.DOWNLOAD_DIR + name);
        long fileGoneAt = -1;
        long indexGoneAt = -1;
        try {
            PromptHandle prompt = reporter.show(Prompt.action(context.getString(R.string.media_scan_prompt, name),
                    R.string.answer_done).build());
            Answer answer;
            long doneAt = -1;
            while (true) {
                answer = prompt.answer();
                if (answer == Answer.SKIP) return b.skip("Skipped by the person");
                long now = SystemClock.elapsedRealtime();
                boolean listed = MediaFiles.listed(context, uri);
                boolean readable = listed && MediaFiles.readable(context, uri);
                if (!readable && fileGoneAt < 0) fileGoneAt = now;
                if (!listed && indexGoneAt < 0) indexGoneAt = now;
                String live = context.getString(R.string.media_scan_live,
                        context.getString(readable ? R.string.present : R.string.gone),
                        context.getString(listed ? R.string.present : R.string.gone));
                // After Done the prompt is gone; the row keeps showing the state.
                prompt.setLive(live);
                reporter.progress(live);
                if (indexGoneAt >= 0) break;
                if (answer == Answer.YES && doneAt < 0) doneAt = now;
                // After Done, or once the file is gone, give the index its time, then stop waiting.
                long since = fileGoneAt >= 0 ? fileGoneAt : doneAt;
                if (since >= 0 && now - since > INDEX_WAIT_MS) break;
                reporter.sleep(1000);
            }
            prompt.complete(Answer.EVENT);
        } finally {
            if (MediaFiles.listed(context, uri)) MediaFiles.delete(context, uri);
        }
        if (indexGoneAt >= 0) {
            long lag = fileGoneAt >= 0 ? (indexGoneAt - fileGoneAt) / 1000 : 0;
            b.metric("index_lag_s", lag);
            b.key("index updated in " + lag + " s");
            return b.pass("Deleted in the Files app, and Android's media index dropped it " + lag + " s later");
        }
        if (fileGoneAt >= 0) {
            return b.fail("The file is gone, but Android's media index still lists it after " + INDEX_WAIT_MS / 1000 + " s (no media.scan?)");
        }
        return b.skip("The file was not deleted in the Files app");
    }
}

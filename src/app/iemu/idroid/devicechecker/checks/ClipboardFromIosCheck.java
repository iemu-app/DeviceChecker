// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.CancellationSignal;
import android.os.PersistableBundle;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Hashes;
import app.iemu.idroid.devicechecker.util.Tokens;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * iOS's clipboard reaches Android when an app reads it: the person copies
 * text in another iOS app and comes back; iDroid Emu then offers the new
 * text, and reading it asks iOS for it (iOS may ask the person to allow the
 * paste). The check first puts its own token on the clipboard, so a pass
 * means the text really came from iOS. Only its length is reported.
 */
public final class ClipboardFromIosCheck extends Check {
    /** iOS's paste permission prompt waits for the person. */
    private static final long READ_TIMEOUT_S = 60;

    public ClipboardFromIosCheck() {
        super("clipboard_from_ios", Section.IOS, R.string.check_clipboard_from_ios, R.string.check_clipboard_from_ios_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(final Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        final String own = "DeviceChecker-" + Tokens.token(6);
        final AtomicBoolean changed = new AtomicBoolean();
        final ClipboardManager.OnPrimaryClipChangedListener listener = new ClipboardManager.OnPrimaryClipChangedListener() {
            @Override
            public void onPrimaryClipChanged() {
                changed.set(true);
            }
        };
        final ClipboardManager clipboard = reporter.onScreen(new ScreenTask<ClipboardManager>() {
            @Override
            public ClipboardManager run(Activity activity) {
                ClipboardManager manager = activity.getSystemService(ClipboardManager.class);
                manager.setPrimaryClip(ClipData.newPlainText("DeviceChecker", own));
                manager.addPrimaryClipChangedListener(listener);
                return manager;
            }
        });
        long returnsBefore = reporter.returns();
        try {
            // Setting our own clip fires the listener once; only later changes count.
            reporter.sleep(300);
            changed.set(false);
            PromptHandle prompt = reporter.show(Prompt.action(context.getString(R.string.clip_in_prompt), R.string.answer_done).build());
            Answer answer;
            while ((answer = prompt.await(500)) == null) {
                // Back from another app with a new clip offered: read it at once.
                if (changed.get() && reporter.returns() > returnsBefore) {
                    reporter.sleep(500);
                    prompt.complete(Answer.EVENT);
                    answer = Answer.EVENT;
                    break;
                }
            }
            if (answer == Answer.SKIP) return b.skip("Skipped by the person");
            b.metric("clip_changed_signal", changed.get()).metric("returned_to_app", reporter.returns() > returnsBefore)
                    .metric("completed_by", answer == Answer.EVENT ? "the app (clip offered after returning)" : "the person (Done)");
            reporter.progress(context.getString(R.string.clip_in_reading));
            final Activity activity = reporter.onScreen(new ScreenTask<Activity>() {
                @Override
                public Activity run(Activity activity) {
                    return activity;
                }
            });
            // Android lets only the focused app read the clipboard; the read may
            // wait for the person to allow the paste in iOS, so it runs with a time limit.
            ExecutorService reader = Executors.newSingleThreadExecutor();
            Future<String[]> read = reader.submit(new Callable<String[]>() {
                @Override
                public String[] call() {
                    ClipData clip = clipboard.getPrimaryClip();
                    if (clip == null || clip.getItemCount() == 0) return null;
                    ClipDescription description = clip.getDescription();
                    PersistableBundle extras = description.getExtras();
                    CharSequence text = clip.getItemAt(0).coerceToText(activity);
                    return new String[] {text == null ? "" : text.toString(), description.getMimeTypeCount() > 0
                            ? description.getMimeType(0) : "none", extras == null ? "" : extras.keySet().toString()};
                }
            });
            String[] clip;
            try {
                clip = read.get(READ_TIMEOUT_S, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                read.cancel(true);
                return b.fail("Reading the clipboard did not finish within " + READ_TIMEOUT_S + " s");
            } finally {
                reader.shutdownNow();
            }
            if (clip == null) return b.fail("The clipboard is empty: nothing came from iOS (was the paste allowed?)");
            String text = clip[0];
            b.metric("mime", clip[1]).metric("description_extras", clip[2]).metric("length", text.length())
                    .metric("sha256_prefix", Hashes.sha256(text.getBytes(StandardCharsets.UTF_8)).substring(0, 12));
            if (text.isEmpty()) return b.fail("The clipboard has no text: nothing came from iOS (was the paste allowed?)");
            if (text.equals(own)) return b.fail("The clipboard still holds DeviceChecker's own token: the text copied in iOS did not arrive");
            b.key(text.length() + " characters");
            return b.pass("Read " + text.length() + " characters copied in iOS");
        } finally {
            reporter.post(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    clipboard.removePrimaryClipChangedListener(listener);
                    return null;
                }
            });
        }
    }
}

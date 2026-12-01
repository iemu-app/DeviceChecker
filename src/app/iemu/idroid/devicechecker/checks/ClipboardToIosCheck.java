// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Tokens;

/** Android's clipboard reaches iOS: the person pastes a fresh token in an iOS app. */
public final class ClipboardToIosCheck extends Check {
    public ClipboardToIosCheck() {
        super("clipboard_to_ios", Section.IOS, R.string.check_clipboard_to_ios, R.string.check_clipboard_to_ios_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        final String token = "DeviceChecker-" + Tokens.token(6);
        reporter.onScreen(new ScreenTask<Void>() {
            @Override
            public Void run(Activity activity) {
                activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("DeviceChecker", token));
                return null;
            }
        });
        b.metric("token", token);
        Answer answer = reporter.ask(Prompt.question(context.getString(R.string.clip_out_question, token)).build());
        return answered(answer, b, "The token pasted in iOS", "The token did not paste in iOS");
    }
}

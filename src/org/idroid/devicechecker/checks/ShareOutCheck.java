// SPDX-License-Identifier: Apache-2.0
package org.idroid.devicechecker.checks;

import android.content.Context;
import android.content.Intent;
import android.os.CancellationSignal;

import org.idroid.devicechecker.R;
import org.idroid.devicechecker.core.Answer;
import org.idroid.devicechecker.core.Check;
import org.idroid.devicechecker.core.Kind;
import org.idroid.devicechecker.core.Prompt;
import org.idroid.devicechecker.core.Reporter;
import org.idroid.devicechecker.core.Result;
import org.idroid.devicechecker.core.Section;
import org.idroid.devicechecker.util.Tokens;

/**
 * Android's share sheet is the device's: Intent.createChooser opens iDroid's
 * chooser, which hands the text and Android's own targets to the iOS share
 * sheet.
 */
public final class ShareOutCheck extends Check {
    public ShareOutCheck() {
        super("share_out", Section.IOS, R.string.check_share_out, R.string.check_share_out_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        String text = "DeviceChecker share test " + Tokens.token(4);
        b.metric("text", text);
        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.share_out_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
        reporter.startActivity(Intent.createChooser(send, context.getString(R.string.share_out_chooser)));
        Answer answer = reporter.ask(Prompt.question(context.getString(R.string.share_out_question, text)).build());
        return answered(answer, b, "The iOS share sheet appeared with the text", "The iOS share sheet did not appear");
    }
}

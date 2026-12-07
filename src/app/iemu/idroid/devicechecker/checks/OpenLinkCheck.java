// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Intents;

import java.util.List;

/**
 * A web link that iDroid's "iOS browser" takes opens in the device's default browser. The check sends the link
 * to it by name: Android's own default browser may be another one (a browser app the person installed).
 */
public final class OpenLinkCheck extends Check {
    private static final String URL = "https://example.org/";

    public OpenLinkCheck() {
        super("open_link", Section.IOS, R.string.check_open_link, R.string.check_open_link_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(URL)).addCategory(Intent.CATEGORY_BROWSABLE);
        List<ResolveInfo> handlers = Intents.handlers(context, view);
        b.metric("url", URL).metric("handlers", Intents.describe(handlers));
        if (!Intents.prefer(view, handlers, Intents.BROWSER_PACKAGE)) return b.fail("iDroid's iOS browser does not open https links");
        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.open_link_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");
        reporter.startActivity(view);
        Answer answer = reporter.ask(Prompt.question(context.getString(R.string.open_link_question)).build());
        return answered(answer, b, "The device's browser opened the link", "The device's browser did not open the link");
    }
}

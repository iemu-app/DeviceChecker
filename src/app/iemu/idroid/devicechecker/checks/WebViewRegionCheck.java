// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.os.CancellationSignal;
import android.util.TypedValue;
import android.view.View;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;

/**
 * The WebView's region: Android leaves a hole where the WebView is and the
 * device shows its own web view there. Inside a scrolling list it must move
 * exactly with the text around it, take touches that start on it, and stay
 * under a dialog. Only the device's Metal presentation can show this.
 */
public final class WebViewRegionCheck extends Check {
    private static final String PAGE = "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<style>html,body{margin:0;height:100%;background:#00a693;color:#fff;font-family:sans-serif}"
            + "div{display:flex;height:100%;align-items:center;justify-content:center;font-size:64px;font-weight:bold}"
            + "</style></head><body><div>7</div></body></html>";

    public WebViewRegionCheck() {
        super("webview_region", Section.IOS, R.string.check_webview_region, R.string.check_webview_region_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        final WebView[] web = new WebView[1];
        try {
            reporter.showStage(new ScreenTask<View>() {
                @Override
                public View run(Activity activity) {
                    float density = activity.getResources().getDisplayMetrics().density;
                    ScrollView scroll = new ScrollView(activity);
                    LinearLayout column = new LinearLayout(activity);
                    column.setOrientation(LinearLayout.VERTICAL);
                    for (int i = 12; i > 0; i--) column.addView(line(activity, "Above " + i, density));
                    WebView view = new WebView(activity);
                    web[0] = view;
                    view.loadDataWithBaseURL("https://devicechecker.invalid/", PAGE, "text/html", "utf-8", null);
                    column.addView(view, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (220 * density)));
                    for (int i = 0; i < 12; i++) column.addView(line(activity, "Below " + i, density));
                    scroll.addView(column);
                    // Start with the web view in the middle of the screen.
                    scroll.post(() -> scroll.scrollTo(0, (int) (6 * 48 * density)));
                    return scroll;
                }
            });
            Answer scroll = reporter.ask(Prompt.question(context.getString(R.string.region_scroll_question)).build());
            Answer touch = reporter.ask(Prompt.question(context.getString(R.string.region_touch_question)).build());
            Answer dialog = reporter.askInDialog(context.getString(R.string.region_dialog_question));
            b.metric("aligned_while_scrolling", name(scroll)).metric("touch_goes_to_page", name(touch))
                    .metric("dialog_covers_page", name(dialog));
            b.key(name(scroll) + " · " + name(touch) + " · " + name(dialog));
            if (scroll == Answer.SKIP && touch == Answer.SKIP && dialog == Answer.SKIP) return b.skip("Skipped by the person");
            StringBuilder wrong = new StringBuilder();
            if (scroll == Answer.NO) wrong.append("not aligned while scrolling; ");
            if (touch == Answer.NO) wrong.append("touches on the page moved the list; ");
            if (dialog == Answer.NO) wrong.append("the dialog did not cover the page; ");
            if (wrong.length() > 0) return b.fail("The web view's region: " + wrong.toString().replaceAll("; $", ""));
            if (scroll == Answer.SKIP || touch == Answer.SKIP || dialog == Answer.SKIP) {
                return b.warn("No problem seen, but not every question was answered");
            }
            return b.pass("The web view's region scrolled with the list, took its own touches and stayed under the dialog");
        } finally {
            reporter.hideStage();
            reporter.post(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    if (web[0] != null) web[0].destroy();
                    return null;
                }
            });
        }
    }

    private static String name(Answer answer) {
        return answer.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static TextView line(Activity activity, String text, float density) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        view.setMinHeight((int) (48 * density));
        view.setPadding((int) (16 * density), (int) (12 * density), 0, 0);
        return view;
    }
}

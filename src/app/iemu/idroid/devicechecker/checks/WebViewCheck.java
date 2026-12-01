// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import org.json.JSONObject;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A WebView with a local page (loadDataWithBaseURL) whose script calls back
 * into Java through addJavascriptInterface. On iDroid the page is an iOS
 * WKWebView in the WebView's place, so the bridge crosses to iOS and back.
 */
public final class WebViewCheck extends Check {
    private static final String PAGE = "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<style>body{margin:0;font-family:sans-serif;background:#fff;color:#222}"
            + ".box{margin:24px;padding:32px 16px;border-radius:16px;background:#1e88e5;color:#fff;font-size:24px;text-align:center}"
            + "p{margin:24px;font-size:13px;word-break:break-all}</style></head><body>"
            + "<div class=box id=box>Hello from WebView</div><p id=ua></p><script>"
            + "var info={ua:navigator.userAgent,width:window.innerWidth,height:window.innerHeight,dpr:window.devicePixelRatio,sum:6*7};"
            + "document.getElementById('ua').textContent=info.ua;"
            + "var reply=DeviceChecker.report(JSON.stringify(info));"
            + "document.getElementById('box').textContent='Hello from WebView '+reply;"
            + "</script></body></html>";
    private static final long BRIDGE_TIMEOUT_S = 20;

    public WebViewCheck() {
        super("webview", Section.IOS, R.string.check_webview, R.string.check_webview_desc, Kind.MANUAL);
    }

    /** The object the page calls; JavaScript runs it on a WebView thread, not the main one. */
    public static final class Bridge {
        final CompletableFuture<String> called = new CompletableFuture<>();

        @JavascriptInterface
        public String report(String json) {
            called.complete(json);
            return "✓";
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        PackageInfo provider = WebView.getCurrentWebViewPackage();
        b.metric("provider", provider == null ? "none" : provider.packageName + " " + provider.versionName);
        final Bridge bridge = new Bridge();
        final CompletableFuture<Long> finished = new CompletableFuture<>();
        final long start = SystemClock.elapsedRealtime();
        reporter.progress(context.getString(R.string.webview_progress));
        final WebView[] web = new WebView[1];
        try {
            reporter.showStage(new ScreenTask<View>() {
                @Override
                public View run(Activity activity) {
                    WebView view = new WebView(activity);
                    web[0] = view;
                    view.getSettings().setJavaScriptEnabled(true);
                    view.addJavascriptInterface(bridge, "DeviceChecker");
                    view.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageFinished(WebView v, String url) {
                            finished.complete(SystemClock.elapsedRealtime() - start);
                        }
                    });
                    view.loadDataWithBaseURL("https://devicechecker.invalid/", PAGE, "text/html", "utf-8", null);
                    return view;
                }
            });
            String json = null;
            try {
                json = bridge.called.get(BRIDGE_TIMEOUT_S, TimeUnit.SECONDS);
                b.metric("bridge_ms", SystemClock.elapsedRealtime() - start);
                JSONObject info = new JSONObject(json);
                b.metric("user_agent", info.optString("ua")).metric("page_width", info.optInt("width"))
                        .metric("page_height", info.optInt("height")).metric("device_pixel_ratio", info.optDouble("dpr"))
                        .metric("script_sum", info.optInt("sum"));
            } catch (TimeoutException e) {
                b.metric("bridge", "no call within " + BRIDGE_TIMEOUT_S + " s");
            }
            b.metric("page_finished_ms", finished.isDone() ? String.valueOf(finished.get()) : "not reported");
            Answer answer = reporter.ask(Prompt.question(context.getString(R.string.webview_question)).build());
            b.metric("page_visible", answer.name().toLowerCase(java.util.Locale.ROOT));
            boolean bridged = json != null;
            b.key((bridged ? "bridge ok" : "no bridge") + " · " + answer.name().toLowerCase(java.util.Locale.ROOT));
            if (!bridged) return b.fail("The page's JavaScript never reached the app's interface");
            if (answer == Answer.NO) return b.fail("The JavaScript bridge worked, but the page was not visible");
            if (answer == Answer.SKIP) return b.warn("The JavaScript bridge worked; the page's look was not judged");
            return b.pass("The page showed, and its JavaScript called the app and got the answer back");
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
}

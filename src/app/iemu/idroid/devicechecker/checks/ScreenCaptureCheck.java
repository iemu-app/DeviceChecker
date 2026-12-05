// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.iemu.idroid.devicechecker.ProjectionService;
import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.ActivityResult;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Errors;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Screen captures show what the device draws: iDroid's WebViews are iOS web
 * views in a hole Android leaves, which captures used to show black, and
 * SurfaceFlinger now asks the host for its picture of them while something
 * captures. A web page of four colours sits on screen above a block Android
 * draws and a bar it moves (so the screen changes and frames keep coming);
 * the person allows a screen capture (MediaProjection), and the frames of a
 * virtual display that mirrors the screen must show the four colours where
 * the page is. The report has the time to the first frame and to the first
 * frame with the page, each frame's delivery time and interval, and the
 * frame rate.
 */
public final class ScreenCaptureCheck extends Check {
    /** Red, green, blue and yellow from the top left in reading order: a capture can tell the page from a hole. */
    private static final String PAGE = "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<style>html,body{margin:0;height:100%}div{position:fixed;width:50%;height:50%}</style></head><body>"
            + "<div style='left:0;top:0;background:#ff0000'></div>"
            + "<div style='right:0;top:0;background:#00ff00'></div>"
            + "<div style='left:0;bottom:0;background:#0000ff'></div>"
            + "<div style='right:0;bottom:0;background:#ffff00'></div></body></html>";
    private static final int[] COLOURS = {0xff0000, 0x00ff00, 0x0000ff, 0xffff00};
    private static final String[] NAMES = {"red", "green", "blue", "yellow"};
    /** The block Android draws itself: a capture that misses it is wrong as a whole, not only where the page is. */
    private static final int BLOCK = 0xff00ff;
    private static final int TOLERANCE = 60;
    /** Below this on every channel a sample is black, the hole a capture without the host's picture shows. */
    private static final int BLACK = 24;
    /**
     * The app op that, allowed (adb shell appops set app.iemu.idroid.devicechecker PROJECT_MEDIA allow),
     * lets Android's consent screen grant a capture without asking: how automation runs this check.
     */
    private static final String OP_PROJECT_MEDIA = "android:project_media";
    private static final long PAGE_LOAD_MS = 10_000;
    private static final long SERVICE_MS = 5000;
    private static final long SETTLE_MS = 800;
    private static final long FIRST_FRAME_MS = 5000;
    private static final long MEASURE_MS = 2000;
    /** How much longer to wait for the page once measured, while the host's picture may still be coming. */
    private static final long PAGE_EXTRA_MS = 3000;
    /** The capture's longer side at most: enough to find the page, cheap to deliver. */
    private static final int MAX_EDGE = 1280;
    private static final int GRID = 5;

    public ScreenCaptureCheck() {
        super("screen_capture", Section.IOS, R.string.check_screen_capture, R.string.check_screen_capture_desc,
                Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        MediaProjectionManager projections = context.getSystemService(MediaProjectionManager.class);
        if (projections == null) return b.fail("Android has no media projection service");
        final CompletableFuture<Long> loaded = new CompletableFuture<>();
        final View[] views = new View[2];
        final long shown = SystemClock.elapsedRealtime();
        try {
            reporter.showStage(new ScreenTask<View>() {
                @Override
                public View run(Activity activity) {
                    float density = activity.getResources().getDisplayMetrics().density;
                    int pad = (int) (16 * density);
                    LinearLayout column = new LinearLayout(activity);
                    column.setOrientation(LinearLayout.VERTICAL);
                    column.setPadding(pad, pad, pad, pad);
                    TextView label = new TextView(activity);
                    label.setText(R.string.capture_stage_label);
                    column.addView(label);
                    WebView page = new WebView(activity);
                    page.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageFinished(WebView view, String url) {
                            loaded.complete(SystemClock.elapsedRealtime() - shown);
                        }
                    });
                    page.loadDataWithBaseURL("https://devicechecker.invalid/", PAGE, "text/html", "utf-8", null);
                    column.addView(page, spaced(LinearLayout.LayoutParams.MATCH_PARENT, (int) (160 * density), pad));
                    View block = new View(activity);
                    block.setBackgroundColor(0xff000000 | BLOCK);
                    column.addView(block, spaced(LinearLayout.LayoutParams.MATCH_PARENT, (int) (40 * density), pad));
                    column.addView(new Ticker(activity), spaced(LinearLayout.LayoutParams.MATCH_PARENT, (int) (8 * density), pad));
                    views[0] = page;
                    views[1] = block;
                    return column;
                }
            });

            boolean granted = projectionAllowed(context);
            b.metric("consent", granted ? "granted by the app op" : "asked");
            if (!granted) {
                Answer answer = reporter.ask(Prompt.action(context.getString(R.string.capture_prompt), R.string.answer_start).build());
                if (answer != Answer.YES) return b.skip("Skipped by the person");
            }
            Intent consent = Build.VERSION.SDK_INT >= 34
                    ? projections.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    : projections.createScreenCaptureIntent();
            ActivityResult result = reporter.startForResult(consent);
            if (result.resultCode != Activity.RESULT_OK || result.data == null) {
                b.metric("consent_result", "declined");
                return b.skip(granted ? "Android declined the screen capture" : "The person did not allow the screen capture");
            }
            b.metric("consent_result", "allowed");
            reporter.progress(context.getString(R.string.capture_progress));
            try {
                b.metric("page_loaded_ms", loaded.get(PAGE_LOAD_MS, TimeUnit.MILLISECONDS));
            } catch (TimeoutException e) {
                b.metric("page_loaded_ms", "not reported in " + PAGE_LOAD_MS / 1000 + " s");
            }
            return capture(context, reporter, projections, result, views, b);
        } finally {
            reporter.hideStage();
            reporter.post(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    if (views[0] instanceof WebView) ((WebView) views[0]).destroy();
                    return null;
                }
            });
        }
    }

    /** Turns the consent into a mirroring virtual display, watches its frames and judges them. */
    private static Result capture(Context context, Reporter reporter, MediaProjectionManager projections,
                                  ActivityResult consent, final View[] views, Result.Builder b) throws Exception {
        try {
            ProjectionService.start(context, SERVICE_MS);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            ProjectionService.stop(context);
            return b.fail("The capture's foreground service did not start: " + Errors.describe(e));
        }
        HandlerThread thread = new HandlerThread("capture");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        MediaProjection projection = null;
        VirtualDisplay display = null;
        ImageReader reader = null;
        Frames frames = null;
        final AtomicBoolean stopped = new AtomicBoolean();
        long start;
        try {
            try {
                projection = projections.getMediaProjection(consent.resultCode, consent.data);
            } catch (SecurityException | IllegalStateException e) {
                return b.fail("Android refused the media projection: " + Errors.describe(e));
            }
            if (projection == null) return b.fail("Android gave no media projection for the consent");
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopped.set(true);
                }
            }, handler);
            // The consent screen is gone and the page is back in its place.
            reporter.sleep(SETTLE_MS);
            final Layout layout = reporter.onScreen(new ScreenTask<Layout>() {
                @Override
                public Layout run(Activity activity) {
                    Layout l = new Layout();
                    l.page = onScreen(views[0]);
                    l.block = onScreen(views[1]);
                    Rect visible = new Rect();
                    l.pageVisible = views[0].getGlobalVisibleRect(visible) && visible.width() == views[0].getWidth()
                            && visible.height() == views[0].getHeight();
                    Rect bounds = activity.getWindowManager().getMaximumWindowMetrics().getBounds();
                    l.displayWidth = bounds.width();
                    l.displayHeight = bounds.height();
                    l.dpi = activity.getResources().getConfiguration().densityDpi;
                    l.fit();
                    return l;
                }
            });
            b.metric("display_size", layout.displayWidth + "x" + layout.displayHeight)
                    .metric("capture_size", layout.width + "x" + layout.height)
                    .metric("page_on_screen", layout.page.toShortString());
            if (!layout.pageVisible || layout.page.width() < 16 || layout.page.height() < 16) {
                return b.skip("The web page does not fit on the screen: hold the device upright and run the check again");
            }
            reader = ImageReader.newInstance(layout.width, layout.height, PixelFormat.RGBA_8888, 3);
            frames = new Frames(layout);
            reader.setOnImageAvailableListener(frames, handler);
            start = System.nanoTime();
            display = projection.createVirtualDisplay("DeviceChecker capture", layout.width, layout.height, layout.dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
            if (display == null) return b.fail("Android made no virtual display for the capture");

            // The first frame, then 2 s of frames; a little longer while the page has not shown.
            long began = SystemClock.elapsedRealtime();
            long firstSeen = -1;
            while (!stopped.get()) {
                reporter.sleep(100);
                long now = SystemClock.elapsedRealtime();
                int count;
                int pages;
                synchronized (frames) {
                    count = frames.count;
                    pages = frames.pages;
                }
                if (count == 0) {
                    if (now - began > FIRST_FRAME_MS) break;
                    continue;
                }
                if (firstSeen < 0) firstSeen = now;
                if (now - firstSeen >= MEASURE_MS && (pages > 0 || now - firstSeen >= MEASURE_MS + PAGE_EXTRA_MS)) break;
            }
        } finally {
            if (frames != null) frames.close();
            if (display != null) display.release();
            if (projection != null) projection.stop();
            // Closed on the capture thread, after any frame it is still looking at.
            final ImageReader closing = reader;
            if (closing != null) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        closing.close();
                    }
                });
            }
            thread.quitSafely();
            ProjectionService.stop(context);
        }

        synchronized (frames) {
            b.metric("frames", frames.count).metric("projection_stopped_early", stopped.get());
            if (frames.count == 0) {
                b.key("no frames");
                return b.fail("The screen capture delivered no frame in " + FIRST_FRAME_MS / 1000 + " s"
                        + (stopped.get() ? "; Android stopped the projection" : ""));
            }
            double seconds = (frames.last - frames.first) / 1e9;
            double fps = frames.count > 1 && seconds > 0 ? (frames.count - 1) / seconds : 0;
            long firstMs = (frames.first - start) / 1_000_000;
            long pageMs = frames.firstPage < 0 ? -1 : (frames.firstPage - start) / 1_000_000;
            b.metric("first_frame_ms", firstMs).metric("first_page_frame_ms", pageMs)
                    .metric("page_frames", frames.pages).metric("black_page_frames", frames.holes)
                    .metric("block_frames", frames.blocks).metric("capture_s", seconds).metric("fps", fps)
                    .metric("delivery_p50_ms", ms(frames.latencies, 0.5)).metric("delivery_max_ms", ms(frames.latencies, 1))
                    .metric("interval_p50_ms", ms(frames.intervals, 0.5)).metric("interval_max_ms", ms(frames.intervals, 1))
                    .metric("last_frame", frames.latest.toString());
            b.line("Delivery is from the frame's timestamp to the app; -1 when the timestamps are not comparable.");
            b.line("The page's samples come from the middle 60%% of each quarter, %d x %d per quarter; a colour matches within %d on each channel.",
                    GRID, GRID, TOLERANCE);
            String rate = Fmt.f1(fps) + " fps";
            if (frames.pages == 0) {
                b.key("no page · " + rate);
                if (frames.blocks == 0) {
                    return b.fail("The capture shows neither the web page nor Android's own block where they are: "
                            + frames.latest);
                }
                if (frames.latest.hole) {
                    return b.fail("The web page's region is black in the screen capture: no picture of it came from iOS");
                }
                return b.fail("The web page's region does not show its four colours in the screen capture: " + frames.latest);
            }
            b.key("page shown · " + rate);
            String summary = "The web page showed in " + frames.pages + " of " + frames.count + " frames, first after "
                    + pageMs + " ms; " + rate;
            if (!frames.latest.page) return b.warn(summary + ", but not in the last frame: " + frames.latest);
            if (frames.blocks == 0) return b.warn(summary + ", but Android's own block never showed where it is");
            return b.pass(summary);
        }
    }

    private static LinearLayout.LayoutParams spaced(int width, int height, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = top;
        return params;
    }

    private static Rect onScreen(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return new Rect(at[0], at[1], at[0] + view.getWidth(), at[1] + view.getHeight());
    }

    /** Whether the projection app op is allowed, so Android's consent screen grants without asking. */
    private static boolean projectionAllowed(Context context) {
        try {
            AppOpsManager ops = context.getSystemService(AppOpsManager.class);
            return ops.unsafeCheckOpNoThrow(OP_PROJECT_MEDIA, Process.myUid(), context.getPackageName())
                    == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** A share of the values, in milliseconds: 0.5 the median, 1 the largest; -1 when there is none. */
    private static double ms(List<Long> nanos, double fraction) {
        if (nanos.isEmpty()) return -1;
        List<Long> sorted = new ArrayList<>(nanos);
        Collections.sort(sorted);
        int index = Math.max(0, Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * fraction) - 1));
        return sorted.get(index) / 1e6;
    }

    /** Where the page and the block are on the display, and the capture's size; display pixels. */
    private static final class Layout {
        Rect page;
        Rect block;
        boolean pageVisible;
        int displayWidth;
        int displayHeight;
        int dpi;
        int width;
        int height;
        double scale;
        double offsetX;
        double offsetY;

        void fit() {
            double s = Math.min(1.0, MAX_EDGE / (double) Math.max(displayWidth, displayHeight));
            width = Math.max(2, (int) Math.round(displayWidth * s) & ~1);
            height = Math.max(2, (int) Math.round(displayHeight * s) & ~1);
            // A mirror fits the display into the virtual display and keeps its shape.
            scale = Math.min(width / (double) displayWidth, height / (double) displayHeight);
            offsetX = (width - displayWidth * scale) / 2;
            offsetY = (height - displayHeight * scale) / 2;
        }

        int x(double displayX) {
            return Math.max(0, Math.min(width - 1, (int) (offsetX + displayX * scale)));
        }

        int y(double displayY) {
            return Math.max(0, Math.min(height - 1, (int) (offsetY + displayY * scale)));
        }
    }

    /** What one frame shows where the page and the block are. */
    private static final class Look {
        final boolean[] quarters = new boolean[4];
        final int[] means = new int[4];
        boolean page;
        boolean hole;
        boolean block;

        @Override
        public String toString() {
            StringBuilder text = new StringBuilder();
            for (int q = 0; q < 4; q++) {
                text.append(NAMES[q]).append(quarters[q] ? " ok" : " no")
                        .append(String.format(Locale.ROOT, " (#%06x), ", means[q]));
            }
            return text.append("block ").append(block ? "ok" : "no").append(hole ? ", page region black" : "").toString();
        }
    }

    /** Samples the page's quarters and the block in a frame. */
    private static Look look(Image image, Layout layout) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer pixels = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        Look look = new Look();
        int black = 0;
        int samples = 0;
        double halfWidth = layout.page.width() / 2.0;
        double halfHeight = layout.page.height() / 2.0;
        boolean all = true;
        for (int q = 0; q < 4; q++) {
            double left = layout.page.left + (q % 2) * halfWidth;
            double top = layout.page.top + (q / 2) * halfHeight;
            int matches = 0;
            long r = 0;
            long g = 0;
            long bl = 0;
            for (int i = 0; i < GRID; i++) {
                for (int j = 0; j < GRID; j++) {
                    double fx = 0.2 + 0.6 * i / (GRID - 1);
                    double fy = 0.2 + 0.6 * j / (GRID - 1);
                    int rgb = pixel(pixels, pixelStride, rowStride, layout.x(left + halfWidth * fx), layout.y(top + halfHeight * fy));
                    if (near(rgb, COLOURS[q])) matches++;
                    if (((rgb >> 16) & 0xff) < BLACK && ((rgb >> 8) & 0xff) < BLACK && (rgb & 0xff) < BLACK) black++;
                    r += (rgb >> 16) & 0xff;
                    g += (rgb >> 8) & 0xff;
                    bl += rgb & 0xff;
                    samples++;
                }
            }
            int n = GRID * GRID;
            look.quarters[q] = matches * 5 >= n * 4;
            look.means[q] = (int) ((r / n) << 16 | (g / n) << 8 | bl / n);
            all &= look.quarters[q];
        }
        look.page = all;
        look.hole = black * 10 >= samples * 9;
        int matches = 0;
        int n = 0;
        for (int i = 0; i < GRID; i++) {
            for (int j = 0; j < 3; j++) {
                double x = layout.block.left + layout.block.width() * (0.2 + 0.6 * i / (GRID - 1));
                double y = layout.block.top + layout.block.height() * (0.25 + 0.25 * j);
                if (near(pixel(pixels, pixelStride, rowStride, layout.x(x), layout.y(y)), BLOCK)) matches++;
                n++;
            }
        }
        look.block = matches * 5 >= n * 4;
        return look;
    }

    /** One pixel of an RGBA_8888 frame as 0xRRGGBB; a transparent one is black. */
    private static int pixel(ByteBuffer pixels, int pixelStride, int rowStride, int x, int y) {
        int at = y * rowStride + x * pixelStride;
        if (at < 0 || at + 3 >= pixels.limit()) return 0;
        if ((pixels.get(at + 3) & 0xff) == 0) return 0;
        return (pixels.get(at) & 0xff) << 16 | (pixels.get(at + 1) & 0xff) << 8 | (pixels.get(at + 2) & 0xff);
    }

    private static boolean near(int rgb, int expected) {
        for (int shift = 0; shift <= 16; shift += 8) {
            if (Math.abs(((rgb >> shift) & 0xff) - ((expected >> shift) & 0xff)) > TOLERANCE) return false;
        }
        return true;
    }

    /** Looks at each frame as it arrives, on the capture thread; read under its lock. */
    private static final class Frames implements ImageReader.OnImageAvailableListener {
        private final Layout mLayout;
        private boolean mClosed;
        int count;
        long first = -1;
        long last = -1;
        long firstPage = -1;
        int pages;
        int holes;
        int blocks;
        Look latest;
        final List<Long> latencies = new ArrayList<>();
        final List<Long> intervals = new ArrayList<>();

        Frames(Layout layout) {
            mLayout = layout;
        }

        synchronized void close() {
            mClosed = true;
        }

        @Override
        public void onImageAvailable(ImageReader reader) {
            synchronized (this) {
                if (mClosed) return;
            }
            Image image;
            try {
                image = reader.acquireLatestImage();
            } catch (IllegalStateException e) {
                return;
            }
            if (image == null) return;
            try {
                long now = System.nanoTime();
                long stamp = image.getTimestamp();
                Look look = look(image, mLayout);
                synchronized (this) {
                    if (mClosed) return;
                    if (first < 0) first = now;
                    else intervals.add(now - last);
                    last = now;
                    count++;
                    // The buffer's timestamp is CLOCK_MONOTONIC, as System.nanoTime() is, when the producer set none.
                    long latency = now - stamp;
                    if (stamp > 0 && latency >= 0 && latency < 5_000_000_000L) latencies.add(latency);
                    if (look.page) {
                        pages++;
                        if (firstPage < 0) firstPage = now;
                    }
                    if (look.hole) holes++;
                    if (look.block) blocks++;
                    latest = look;
                }
            } finally {
                image.close();
            }
        }
    }

    /** A bar that moves every frame, so the screen keeps changing and the mirror keeps getting frames. */
    private static final class Ticker extends View {
        private final Paint mPaint = new Paint();
        private final long mStart = SystemClock.uptimeMillis();

        Ticker(Context context) {
            super(context);
            mPaint.setColor(Color.GRAY);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float t = ((SystemClock.uptimeMillis() - mStart) % 1500) / 1500f;
            float width = getWidth() / 6f;
            float x = t * (getWidth() + width) - width;
            canvas.drawRect(x, 0, x + width, getHeight(), mPaint);
            postInvalidateOnAnimation();
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.FrameMetrics;
import android.view.View;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * On-screen rendering through hwui: an animated drawing above a list that
 * scrolls by itself, the way the launcher and Settings scroll, measured with
 * the window's frame metrics for about three seconds.
 */
public final class UiCheck extends Check {
    private static final long WARM_UP_MS = 500;
    private static final long MEASURE_MS = 3000;

    public UiCheck() {
        super("ui", Section.GRAPHICS, R.string.check_ui, R.string.check_ui_desc, Kind.AUTOMATIC);
    }

    /** One frame: total duration, deadline (0 when unknown), GPU duration (0 when unknown), intended vsync. */
    private static final class Frames implements Window.OnFrameMetricsAvailableListener {
        final List<long[]> frames = Collections.synchronizedList(new ArrayList<long[]>());
        volatile boolean recording;
        volatile int dropped;

        @Override
        public void onFrameMetricsAvailable(Window window, FrameMetrics metrics, int droppedReports) {
            // The metrics object is reused after this call returns: copy the values now.
            if (!recording || metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1) return;
            dropped += droppedReports;
            long deadline = Build.VERSION.SDK_INT >= 31 ? metrics.getMetric(FrameMetrics.DEADLINE) : 0;
            long gpu = Build.VERSION.SDK_INT >= 31 ? metrics.getMetric(FrameMetrics.GPU_DURATION) : 0;
            frames.add(new long[] {metrics.getMetric(FrameMetrics.TOTAL_DURATION), deadline, gpu,
                metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)});
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.ui_progress));
        final Frames frames = new Frames();
        HandlerThread thread = new HandlerThread("frame-metrics");
        thread.start();
        final Handler handler = new Handler(thread.getLooper());
        final Scroller[] scroller = new Scroller[1];
        final float[] refresh = new float[1];
        try {
            reporter.showStage(new ScreenTask<View>() {
                @Override
                public View run(Activity activity) {
                    LinearLayout stage = new LinearLayout(activity);
                    stage.setOrientation(LinearLayout.VERTICAL);
                    stage.addView(new Animation(activity), new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                            (int) (160 * activity.getResources().getDisplayMetrics().density)));
                    ListView list = new ListView(activity);
                    List<String> rows = new ArrayList<>();
                    for (int i = 1; i <= 400; i++) rows.add("Row " + i + " · the quick brown fox jumps over the lazy dog");
                    list.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, rows));
                    stage.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
                    activity.getWindow().addOnFrameMetricsAvailableListener(frames, handler);
                    refresh[0] = activity.getDisplay().getRefreshRate();
                    scroller[0] = new Scroller(list);
                    scroller[0].start();
                    return stage;
                }
            });
            reporter.sleep(WARM_UP_MS);
            frames.recording = true;
            reporter.sleep(MEASURE_MS);
            frames.recording = false;
        } finally {
            reporter.post(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    if (scroller[0] != null) scroller[0].stop();
                    try {
                        activity.getWindow().removeOnFrameMetricsAvailableListener(frames);
                    } catch (IllegalArgumentException notAdded) {
                        // The stage never appeared.
                    }
                    return null;
                }
            });
            reporter.hideStage();
            thread.quitSafely();
        }

        List<long[]> list;
        synchronized (frames.frames) {
            list = new ArrayList<>(frames.frames);
        }
        Result.Builder b = Result.builder();
        double interval = refresh[0] > 0 ? 1000.0 / refresh[0] : 1000.0 / 60;
        b.metric("refresh_rate_hz", refresh[0]).metric("frames", list.size()).metric("dropped_reports", frames.dropped);
        if (list.size() < 10) {
            return b.fail("Only " + list.size() + " frames reported in " + MEASURE_MS / 1000 + " s of animation");
        }
        List<Double> totals = new ArrayList<>();
        int janky = 0;
        double gpuSum = 0;
        for (long[] frame : list) {
            double ms = frame[0] / 1e6;
            totals.add(ms);
            double deadline = frame[1] > 0 ? frame[1] / 1e6 : interval;
            if (ms > deadline) janky++;
            gpuSum += frame[2] / 1e6;
        }
        Collections.sort(totals);
        double mean = 0;
        for (double t : totals) mean += t;
        mean /= totals.size();
        double p50 = totals.get(totals.size() / 2);
        double p95 = totals.get(Math.min(totals.size() - 1, (int) Math.ceil(totals.size() * 0.95) - 1));
        long span = list.get(list.size() - 1)[3] - list.get(0)[3];
        double fps = span > 0 ? (list.size() - 1) / (span / 1e9) : 0;
        double jankPercent = 100.0 * janky / list.size();
        b.metric("frame_mean_ms", mean).metric("frame_p50_ms", p50).metric("frame_p95_ms", p95)
                .metric("janky_percent", jankPercent).metric("delivered_fps", fps);
        if (Build.VERSION.SDK_INT >= 31) b.metric("gpu_mean_ms", gpuSum / list.size());
        b.line("A frame is janky when it took longer than its deadline (or than one refresh interval, %s ms).", Fmt.f1(interval));
        b.key("p95 " + Fmt.f1(p95) + " ms · " + Fmt.f0(fps) + " fps");
        String summary = String.format(java.util.Locale.ROOT, "%d frames: mean %s ms, p95 %s ms, %s%% janky, %s fps at %s Hz",
                list.size(), Fmt.f1(mean), Fmt.f1(p95), Fmt.f0(jankPercent), Fmt.f0(fps), Fmt.f0(refresh[0]));
        if (p95 > 2 * interval) return b.warn(summary + "; p95 is more than twice the refresh interval");
        return b.pass(summary);
    }

    /** Scrolls the list a little every frame and turns at either end. */
    private static final class Scroller implements Choreographer.FrameCallback {
        private final ListView mList;
        private final int mStep;
        private int mDirection = 1;
        private boolean mRunning;

        Scroller(ListView list) {
            mList = list;
            mStep = (int) (6 * list.getResources().getDisplayMetrics().density);
        }

        void start() {
            mRunning = true;
            Choreographer.getInstance().postFrameCallback(this);
        }

        void stop() {
            mRunning = false;
            Choreographer.getInstance().removeFrameCallback(this);
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (!mRunning) return;
            if (!mList.canScrollList(mDirection)) mDirection = -mDirection;
            mList.scrollListBy(mStep * mDirection);
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    /** Circles on Lissajous paths and a turning bar: something new to draw every frame. */
    private static final class Animation extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final long mStart = SystemClock.uptimeMillis();
        private int mFrame;

        Animation(Context context) {
            super(context);
            mPaint.setTextSize(14 * context.getResources().getDisplayMetrics().density);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float t = (SystemClock.uptimeMillis() - mStart) / 1000f;
            int w = getWidth();
            int h = getHeight();
            canvas.drawColor(Color.rgb(20, 24, 40));
            for (int i = 0; i < 24; i++) {
                float x = w / 2f + (float) Math.sin(t * (0.7 + i * 0.05) + i) * w * 0.42f;
                float y = h / 2f + (float) Math.cos(t * (1.1 + i * 0.03) + i * 2) * h * 0.38f;
                mPaint.setColor(Color.HSVToColor(200, new float[] {(i * 15 + t * 40) % 360, 0.7f, 1f}));
                canvas.drawCircle(x, y, h * 0.08f, mPaint);
            }
            canvas.save();
            canvas.rotate(t * 90, w / 2f, h / 2f);
            mRect.set(w / 2f - h * 0.4f, h / 2f - 6, w / 2f + h * 0.4f, h / 2f + 6);
            mPaint.setColor(Color.WHITE);
            canvas.drawRoundRect(mRect, 6, 6, mPaint);
            canvas.restore();
            canvas.drawText("frame " + (++mFrame), 12, h - 12, mPaint);
            postInvalidateOnAnimation();
        }
    }
}

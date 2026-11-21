// SPDX-License-Identifier: Apache-2.0
package org.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

import org.idroid.devicechecker.R;
import org.idroid.devicechecker.core.Check;
import org.idroid.devicechecker.core.Kind;
import org.idroid.devicechecker.core.Reporter;
import org.idroid.devicechecker.core.Result;
import org.idroid.devicechecker.core.ScreenTask;
import org.idroid.devicechecker.core.Section;
import org.idroid.devicechecker.util.Assets;
import org.idroid.devicechecker.util.Errors;
import org.idroid.devicechecker.util.Fmt;
import org.idroid.devicechecker.util.Media;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Video the way players show it: the H.264 sample decoded straight to a
 * SurfaceView, released at its presentation times and looped for a few
 * seconds, counting the frames the display actually showed. This is the path
 * a video layer takes to the composer (and to the iOS host's own video layer,
 * docs/pip.md in the lineage repository), unlike the ByteBuffer decode checks.
 */
public final class VideoPlaybackCheck extends Check {
    private static final String ASSET = "h264.mp4";
    private static final long PLAY_MS = 6000;
    private static final long LATE_NS = 50_000_000L;

    public VideoPlaybackCheck() {
        super("video_playback", Section.GRAPHICS, R.string.check_video_playback,
                R.string.check_video_playback_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, final Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.video_playback_progress));
        Result.Builder b = Result.builder();
        MediaExtractor extractor = Assets.extractor(context, ASSET);
        HandlerThread thread = new HandlerThread("video-rendered");
        thread.start();
        MediaCodec codec = null;
        try {
            int track = Media.selectTrack(extractor, "video/");
            if (track < 0) return b.fail("The sample " + ASSET + " has no video track");
            MediaFormat format = extractor.getTrackFormat(track);
            String name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format);
            if (name == null) return b.fail("No decoder for " + format.getString(MediaFormat.KEY_MIME));
            b.metric("codec", name);
            long clipUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 3_000_000L;
            int width = format.getInteger(MediaFormat.KEY_WIDTH);
            int height = format.getInteger(MediaFormat.KEY_HEIGHT);

            final CountDownLatch ready = new CountDownLatch(1);
            final Surface[] surface = new Surface[1];
            reporter.showStage(new ScreenTask<View>() {
                @Override
                public View run(Activity activity) {
                    FrameLayout stage = new FrameLayout(activity);
                    SurfaceView view = new SurfaceView(activity);
                    view.getHolder().addCallback(new SurfaceHolder.Callback() {
                        @Override
                        public void surfaceCreated(SurfaceHolder holder) {
                            surface[0] = holder.getSurface();
                            ready.countDown();
                        }

                        @Override
                        public void surfaceChanged(SurfaceHolder holder, int f, int w, int h) {}

                        @Override
                        public void surfaceDestroyed(SurfaceHolder holder) {}
                    });
                    int screen = activity.getResources().getDisplayMetrics().widthPixels;
                    stage.addView(view, new FrameLayout.LayoutParams(screen, screen * height / Math.max(1, width)));
                    return stage;
                }
            });
            if (!ready.await(5, TimeUnit.SECONDS)) return b.fail("The SurfaceView's surface never appeared");

            final AtomicInteger rendered = new AtomicInteger();
            codec = MediaCodec.createByCodecName(name);
            codec.setOnFrameRenderedListener(new MediaCodec.OnFrameRenderedListener() {
                @Override
                public void onFrameRendered(MediaCodec c, long presentationTimeUs, long nanoTime) {
                    rendered.incrementAndGet();
                }
            }, new Handler(thread.getLooper()));
            try {
                codec.configure(format, surface[0], null, 0);
                codec.start();
            } catch (MediaCodec.CodecException e) {
                return b.fail(name + " failed: " + Errors.describe(e));
            }

            // Play in real time from the first frame's release, looping the clip.
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long startNs = -1;
            long loopUs = 0;
            int decoded = 0;
            int late = 0;
            long end = System.nanoTime() + PLAY_MS * 1_000_000L;
            while (System.nanoTime() < end && !signal.isCanceled()) {
                int input = codec.dequeueInputBuffer(5_000);
                if (input >= 0) {
                    ByteBuffer buffer = codec.getInputBuffer(input);
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) {
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        loopUs += clipUs;
                        size = extractor.readSampleData(buffer, 0);
                    }
                    if (size >= 0) {
                        codec.queueInputBuffer(input, 0, size, extractor.getSampleTime() + loopUs, 0);
                        extractor.advance();
                    } else {
                        codec.queueInputBuffer(input, 0, 0, 0, 0);
                    }
                }
                int output = codec.dequeueOutputBuffer(info, 5_000);
                if (output >= 0) {
                    long now = System.nanoTime();
                    if (startNs < 0) startNs = now - info.presentationTimeUs * 1000L;
                    long due = startNs + info.presentationTimeUs * 1000L;
                    if (due < now - LATE_NS) late++;
                    decoded++;
                    codec.releaseOutputBuffer(output, Math.max(due, now));
                }
            }
            // Let the last released frames reach the display before counting.
            reporter.sleep(300);
            double seconds = startNs < 0 ? 0 : (System.nanoTime() - (startNs + 0)) / 1e9;
            int shown = rendered.get();
            double fps = PLAY_MS > 0 ? shown * 1000.0 / PLAY_MS : 0;
            b.metric("decoded_frames", decoded).metric("shown_frames", shown).metric("late_frames", late)
                    .metric("shown_fps", Fmt.f1(fps)).metric("size", width + "x" + height)
                    .metric("played_s", Fmt.f1(Math.min(seconds, PLAY_MS / 1000.0)));
            b.key(Fmt.f0(fps) + " fps");
            String summary = shown + " of " + decoded + " decoded frames shown in " + PLAY_MS / 1000 + " s ("
                    + Fmt.f1(fps) + " fps, " + late + " late) by " + name;
            if (shown == 0) return b.fail("No frame reached the display: " + summary);
            if (fps < 24 || shown < decoded * 9 / 10) return b.warn(summary);
            return b.pass(summary);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (IllegalStateException alreadyStopped) {
                    // Configure failed, or the codec errored.
                }
                codec.release();
            }
            reporter.hideStage();
            extractor.release();
            thread.quitSafely();
        }
    }
}

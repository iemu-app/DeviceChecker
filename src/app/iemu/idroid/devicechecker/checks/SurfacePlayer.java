// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.util.Assets;
import app.iemu.idroid.devicechecker.util.Errors;
import app.iemu.idroid.devicechecker.util.Media;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A video sample decoded straight to a SurfaceView on the check's stage, the
 * way players show video: released at its presentation times, looped, with
 * the frames the display actually showed counted.
 */
final class SurfacePlayer implements AutoCloseable {
    private static final long LATE_NS = 50_000_000L;

    private final String mAsset;
    private final MediaExtractor mExtractor;
    private final HandlerThread mThread = new HandlerThread("video-rendered");
    private final AtomicInteger mRendered = new AtomicInteger();
    private Reporter mReporter;
    private MediaFormat mFormat;
    private MediaCodec mCodec;
    private String mName;
    private long mClipUs;
    private long mStartNs = -1;
    private long mLoopUs;
    private int mDecoded;
    private int mLate;
    private final MediaCodec.BufferInfo mInfo = new MediaCodec.BufferInfo();

    SurfacePlayer(Context context, String asset) throws Exception {
        mAsset = asset;
        mExtractor = Assets.extractor(context, asset);
        mThread.start();
    }

    /**
     * Shows the stage, a SurfaceView as wide as the screen in the picture's
     * proportions once the decoder turns it by `rotation` degrees, and starts
     * decoding to it. Returns why it could not, or null.
     */
    String start(Reporter reporter, int rotation) throws Exception {
        int track = Media.selectTrack(mExtractor, "video/");
        if (track < 0) return "The sample " + mAsset + " has no video track";
        mFormat = mExtractor.getTrackFormat(track);
        mName = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(mFormat);
        if (mName == null) return "No decoder for " + mFormat.getString(MediaFormat.KEY_MIME);
        mClipUs = mFormat.containsKey(MediaFormat.KEY_DURATION) ? mFormat.getLong(MediaFormat.KEY_DURATION) : 3_000_000L;
        final boolean turned = rotation % 180 != 0;
        final int width = turned ? height() : width();
        final int height = turned ? width() : height();

        final CountDownLatch ready = new CountDownLatch(1);
        final Surface[] surface = new Surface[1];
        mReporter = reporter;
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
        if (!ready.await(5, TimeUnit.SECONDS)) return "The SurfaceView's surface never appeared";

        mCodec = MediaCodec.createByCodecName(mName);
        mCodec.setOnFrameRenderedListener(new MediaCodec.OnFrameRenderedListener() {
            @Override
            public void onFrameRendered(MediaCodec c, long presentationTimeUs, long nanoTime) {
                mRendered.incrementAndGet();
            }
        }, new Handler(mThread.getLooper()));
        if (rotation != 0) mFormat.setInteger(MediaFormat.KEY_ROTATION, rotation);
        try {
            mCodec.configure(mFormat, surface[0], null, 0);
            mCodec.start();
        } catch (MediaCodec.CodecException e) {
            return mName + " failed: " + Errors.describe(e);
        }
        return null;
    }

    /** Feeds one sample and releases one frame if either is ready, in real time from the first frame. */
    void step() {
        int input = mCodec.dequeueInputBuffer(5_000);
        if (input >= 0) {
            ByteBuffer buffer = mCodec.getInputBuffer(input);
            int size = mExtractor.readSampleData(buffer, 0);
            if (size < 0) {
                mExtractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                mLoopUs += mClipUs;
                size = mExtractor.readSampleData(buffer, 0);
            }
            if (size >= 0) {
                mCodec.queueInputBuffer(input, 0, size, mExtractor.getSampleTime() + mLoopUs, 0);
                mExtractor.advance();
            } else {
                mCodec.queueInputBuffer(input, 0, 0, 0, 0);
            }
        }
        int output = mCodec.dequeueOutputBuffer(mInfo, 5_000);
        if (output >= 0) {
            long now = System.nanoTime();
            if (mStartNs < 0) mStartNs = now - mInfo.presentationTimeUs * 1000L;
            long due = mStartNs + mInfo.presentationTimeUs * 1000L;
            if (due < now - LATE_NS) mLate++;
            mDecoded++;
            mCodec.releaseOutputBuffer(output, Math.max(due, now));
        }
    }

    String codecName() {
        return mName;
    }

    int width() {
        return mFormat.getInteger(MediaFormat.KEY_WIDTH);
    }

    int height() {
        return mFormat.getInteger(MediaFormat.KEY_HEIGHT);
    }

    /** When the first frame was due, or -1 before it. */
    long startNs() {
        return mStartNs;
    }

    int decoded() {
        return mDecoded;
    }

    int late() {
        return mLate;
    }

    int shown() {
        return mRendered.get();
    }

    @Override
    public void close() {
        if (mCodec != null) {
            try {
                mCodec.stop();
            } catch (IllegalStateException alreadyStopped) {
                // Configure failed, or the codec errored.
            }
            mCodec.release();
        }
        if (mReporter != null) mReporter.hideStage();
        mExtractor.release();
        mThread.quitSafely();
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.MediaStore;

import app.iemu.idroid.devicechecker.CaptureProvider;
import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.ActivityResult;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Intents;

import java.io.File;
import java.util.List;

/**
 * A video through MediaStore.ACTION_VIDEO_CAPTURE, recorded by the iOS camera
 * (a QuickTime file) and written to EXTRA_OUTPUT. It must have a video track
 * Android can read, and a frame of it must decode.
 */
public final class CameraVideoCheck extends Check {
    public CameraVideoCheck() {
        super("camera_video", Section.IOS, R.string.check_camera_video, R.string.check_camera_video_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Intent capture = new Intent(MediaStore.ACTION_VIDEO_CAPTURE);
        List<ResolveInfo> handlers = Intents.handlers(context, capture);
        b.metric("handlers", Intents.describe(handlers));
        if (handlers.isEmpty()) return b.fail("No app handles ACTION_VIDEO_CAPTURE");
        Intents.preferHost(capture, handlers);

        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.camera_video_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");
        String name = "video-" + System.currentTimeMillis() + ".mov";
        File file = CaptureProvider.file(context, name);
        Uri output = CaptureProvider.uri(name);
        capture.putExtra(MediaStore.EXTRA_OUTPUT, output);
        capture.putExtra(MediaStore.EXTRA_DURATION_LIMIT, 10);
        capture.setClipData(ClipData.newRawUri(name, output));
        capture.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ActivityResult result = reporter.startForResult(capture);
            b.metric("result", result.resultCode == Activity.RESULT_OK ? "RESULT_OK" : "code " + result.resultCode);
            long size = file.length();
            b.metric("bytes", size);
            if (size == 0) {
                return b.fail(result.resultCode == Activity.RESULT_OK ? "The camera returned OK but wrote no video"
                        : "No video came back (cancelled in the camera, or the camera is not available)");
            }
            String video = null;
            int width = 0;
            int height = 0;
            long durationUs = 0;
            StringBuilder tracks = new StringBuilder();
            MediaExtractor extractor = new MediaExtractor();
            try {
                extractor.setDataSource(file.getPath());
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat format = extractor.getTrackFormat(i);
                    String mime = format.getString(MediaFormat.KEY_MIME);
                    tracks.append(tracks.length() == 0 ? "" : ", ").append(mime);
                    if (video == null && mime != null && mime.startsWith("video/")) {
                        video = mime;
                        width = format.getInteger(MediaFormat.KEY_WIDTH);
                        height = format.getInteger(MediaFormat.KEY_HEIGHT);
                        if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = format.getLong(MediaFormat.KEY_DURATION);
                    }
                }
            } finally {
                extractor.release();
            }
            b.metric("tracks", tracks.toString());
            if (video == null) return b.fail("The " + Fmt.bytes(size) + " file has no video track Android can read");
            b.metric("video", video).metric("width", width).metric("height", height).metric("duration_s", durationUs / 1e6);
            boolean frame = false;
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(file.getPath());
                Bitmap bitmap = retriever.getFrameAtTime(0);
                frame = bitmap != null;
                if (bitmap != null) bitmap.recycle();
            } catch (RuntimeException e) {
                b.line("Frame decode: " + e);
            } finally {
                retriever.release();
            }
            b.metric("frame_decoded", frame);
            b.key(width + "x" + height + " · " + Fmt.f1(durationUs / 1e6) + " s");
            String summary = String.format(java.util.Locale.ROOT, "A %dx%d %s video of %s s (%s) came back", width, height,
                    video, Fmt.f1(durationUs / 1e6), Fmt.bytes(size));
            if (!frame) return b.warn(summary + ", but no frame of it decoded");
            return b.pass(summary + " and decodes");
        } finally {
            file.delete();
        }
    }
}

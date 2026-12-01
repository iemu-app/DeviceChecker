// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.BitmapFactory;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;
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
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;

/**
 * A photo through MediaStore.ACTION_IMAGE_CAPTURE: the image has no Camera2
 * cameras, and iDroid's host services hand the capture intent to the iOS
 * camera, which writes the JPEG to the app's EXTRA_OUTPUT. Camera2 is listed
 * for information only.
 */
public final class CameraPhotoCheck extends Check {
    public CameraPhotoCheck() {
        super("camera", Section.IOS, R.string.check_camera, R.string.check_camera_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        b.metric("camera2_cameras", camera2(context, b));
        Intent capture = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        List<ResolveInfo> handlers = Intents.handlers(context, capture);
        b.metric("handlers", Intents.describe(handlers));
        if (handlers.isEmpty()) return b.fail("No app handles ACTION_IMAGE_CAPTURE");
        Intents.preferHost(capture, handlers);

        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.camera_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");
        String name = "photo-" + System.currentTimeMillis() + ".jpg";
        File file = CaptureProvider.file(context, name);
        Uri output = CaptureProvider.uri(name);
        capture.putExtra(MediaStore.EXTRA_OUTPUT, output);
        capture.setClipData(ClipData.newRawUri(name, output));
        capture.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            long start = SystemClock.elapsedRealtime();
            ActivityResult result = reporter.startForResult(capture);
            long ms = SystemClock.elapsedRealtime() - start;
            b.metric("result", result.resultCode == Activity.RESULT_OK ? "RESULT_OK" : "code " + result.resultCode)
                    .metric("seconds_in_camera", ms / 1000);
            long size = file.length();
            b.metric("bytes", size);
            if (size == 0) {
                return b.fail(result.resultCode == Activity.RESULT_OK ? "The camera returned OK but wrote no photo"
                        : "No photo came back (cancelled in the camera, or the camera is not available)");
            }
            if (!jpeg(file)) return b.fail("What came back (" + Fmt.bytes(size) + ") is not a JPEG");
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), bounds);
            if (bounds.outWidth <= 0) return b.fail("The JPEG (" + Fmt.bytes(size) + ") does not decode");
            int orientation = new ExifInterface(file.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0);
            b.metric("width", bounds.outWidth).metric("height", bounds.outHeight).metric("exif_orientation", orientation);
            b.key(bounds.outWidth + "x" + bounds.outHeight + " · " + Fmt.bytes(size));
            return b.pass("A " + bounds.outWidth + "x" + bounds.outHeight + " JPEG (" + Fmt.bytes(size) + ") came back");
        } finally {
            file.delete();
        }
    }

    private static boolean jpeg(File file) throws IOException {
        byte[] head = new byte[3];
        try (FileInputStream in = new FileInputStream(file)) {
            return in.read(head) == 3 && (head[0] & 0xff) == 0xff && (head[1] & 0xff) == 0xd8 && (head[2] & 0xff) == 0xff;
        }
    }

    /** Camera2's cameras, which iDroid does not have (0 is expected). */
    static int camera2(Context context, Result.Builder b) {
        try {
            CameraManager cameras = context.getSystemService(CameraManager.class);
            String[] ids = cameras.getCameraIdList();
            for (String id : ids) {
                CameraCharacteristics c = cameras.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                b.line("Camera2 camera %s: facing %s", id, facing == null ? "unknown"
                        : facing == CameraCharacteristics.LENS_FACING_BACK ? "back"
                        : facing == CameraCharacteristics.LENS_FACING_FRONT ? "front" : "external");
            }
            if (ids.length == 0) b.line("Camera2 lists no cameras, as expected on iDroid: the camera is reached through intents.");
            return ids.length;
        } catch (Exception e) {
            b.line("Camera2: " + e);
            return -1;
        }
    }
}

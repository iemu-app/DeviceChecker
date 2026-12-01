// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ext.SdkExtensions;
import android.provider.MediaStore;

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
import app.iemu.idroid.devicechecker.util.Hashes;

import java.io.InputStream;

/**
 * Android's photo picker, which on iDroid shows the iOS photo library (its
 * cloud media provider): the person picks a photo, and its bytes must be
 * readable. The original comes from iOS, from iCloud if need be, only now.
 */
public final class PhotoPickerCheck extends Check {
    public PhotoPickerCheck() {
        super("photos_pick", Section.IOS, R.string.check_photos_pick, R.string.check_photos_pick_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        boolean picker = Build.VERSION.SDK_INT >= 33 || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2;
        Intent pick = picker ? new Intent(MediaStore.ACTION_PICK_IMAGES)
                : new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        b.metric("intent", pick.getAction());
        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.photos_pick_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");
        ActivityResult result = reporter.startForResult(pick);
        Uri uri = null;
        if (result.data != null) {
            uri = result.data.getData();
            if (uri == null && result.data.getClipData() != null && result.data.getClipData().getItemCount() > 0) {
                uri = result.data.getClipData().getItemAt(0).getUri();
            }
        }
        if (uri == null) {
            return result.resultCode == Activity.RESULT_OK ? b.fail("The picker returned OK but no photo")
                    : b.skip("Nothing was picked (cancelled in the picker)");
        }
        String mime = context.getContentResolver().getType(uri);
        b.metric("mime", mime == null ? "unknown" : mime);
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) return b.fail("The picked photo could not be opened");
        long start = System.currentTimeMillis();
        Hashes.Digest digest = Hashes.sha256(in);
        b.metric("bytes", digest.size).metric("read_ms", System.currentTimeMillis() - start).metric("sha256", digest.sha256);
        if (digest.size == 0) return b.fail("The picked photo has no bytes");
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream again = context.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(again, null, bounds);
        }
        b.metric("width", bounds.outWidth).metric("height", bounds.outHeight)
                .metric("decoded_type", bounds.outMimeType == null ? "not decodable" : bounds.outMimeType);
        b.key(bounds.outWidth > 0 ? bounds.outWidth + "x" + bounds.outHeight + " · " + Fmt.bytes(digest.size) : Fmt.bytes(digest.size));
        return b.pass("Read the picked photo: " + Fmt.bytes(digest.size) + (bounds.outWidth > 0
                ? ", " + bounds.outWidth + "x" + bounds.outHeight + " " + bounds.outMimeType : ", dimensions not decodable"));
    }
}

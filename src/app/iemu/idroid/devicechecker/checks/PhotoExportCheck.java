// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.MediaFiles;
import app.iemu.idroid.devicechecker.util.Tokens;

import java.io.ByteArrayOutputStream;

/**
 * Pictures leave Android for iOS Photos: iDroid Emu watches DCIM, Pictures
 * and Movies, adds a picture that has not changed for a while to the iOS
 * library, then removes it from Android. The check saves a picture marked
 * with a token, watches it disappear, and asks whether it reached Photos.
 */
public final class PhotoExportCheck extends Check {
    public PhotoExportCheck() {
        super("photos_export", Section.IOS, R.string.check_photos_export, R.string.check_photos_export_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        String token = Tokens.token(4);
        String name = "devicechecker-" + token + ".png";
        Uri uri = MediaFiles.insert(context, MediaFiles.images(), MediaFiles.PICTURES_DIR, name, "image/png", picture(token));
        b.metric("file", MediaFiles.PICTURES_DIR + name).metric("token", token);
        long saved = SystemClock.elapsedRealtime();
        long goneAfter = -1;
        PromptHandle prompt = reporter.show(Prompt.question(context.getString(R.string.photos_export_prompt, token)).build());
        Answer answer;
        try {
            while ((answer = prompt.await(1000)) == null) {
                long seconds = (SystemClock.elapsedRealtime() - saved) / 1000;
                if (goneAfter < 0 && !MediaFiles.readable(context, uri)) goneAfter = seconds;
                prompt.setLive(goneAfter < 0 ? context.getString(R.string.photos_export_waiting, seconds)
                        : context.getString(R.string.photos_export_moved, goneAfter));
            }
        } finally {
            prompt.complete(Answer.SKIP);
            // Still here: not taken by iDroid Emu, so it would stay behind.
            if (MediaFiles.listed(context, uri) && MediaFiles.readable(context, uri)) MediaFiles.delete(context, uri);
        }
        b.metric("removed_from_android_after_s", goneAfter < 0 ? "not removed" : String.valueOf(goneAfter));
        b.key(goneAfter < 0 ? "still on Android" : "moved after " + goneAfter + " s");
        b.line("iDroid Emu moves a picture from Pictures into iOS Photos once it has stayed unchanged for a while, then deletes it on Android.");
        return answered(answer, b, "The picture reached iOS Photos" + (goneAfter >= 0 ? " and left Android after " + goneAfter + " s" : ""),
                "The picture did not reach iOS Photos" + (goneAfter < 0 ? "; it also stayed on Android" : ""));
    }

    /** A 1080x1080 picture that says DeviceChecker and the token, easy to spot in a library. */
    private static byte[] picture(String token) {
        Bitmap bitmap = Bitmap.createBitmap(1080, 1080, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0, 0, 1080, 1080, Color.rgb(30, 136, 229), Color.rgb(142, 36, 170), Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, 1080, 1080, paint);
        paint.setShader(null);
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(110);
        canvas.drawText("DeviceChecker", 540, 470, paint);
        paint.setTextSize(220);
        paint.setFakeBoldText(true);
        canvas.drawText(token, 540, 720, paint);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        bitmap.recycle();
        return out.toByteArray();
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Hashes;
import app.iemu.idroid.devicechecker.util.Intents;
import app.iemu.idroid.devicechecker.util.MediaFiles;
import app.iemu.idroid.devicechecker.util.Tokens;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * Files open in iOS Quick Look ("iOS Preview"): a PDF and a PNG in
 * Download/DeviceChecker, opened with ACTION_VIEW. A file in the shared
 * storage opens in place, so markup the person draws on the PNG is written
 * back to the same file; the check compares its SHA-256 before and after.
 */
public final class PreviewCheck extends Check {
    public PreviewCheck() {
        super("preview", Section.IOS, R.string.check_preview, R.string.check_preview_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        String token = Tokens.token(4);
        Uri pdf = null;
        Uri png = null;
        try {
            pdf = MediaFiles.insert(context, MediaFiles.downloads(), MediaFiles.DOWNLOAD_DIR, "preview-" + token + ".pdf",
                    "application/pdf", pdf(token));
            png = MediaFiles.insert(context, MediaFiles.downloads(), MediaFiles.DOWNLOAD_DIR, "preview-" + token + ".png",
                    "image/png", png(token));

            // The PDF: opened, looked at, closed with Done in Quick Look.
            Intent viewPdf = view(context, pdf, "application/pdf", b, "pdf_handlers");
            Answer ready = reporter.ask(Prompt.action(context.getString(R.string.preview_pdf_prompt), R.string.answer_start).build());
            if (ready != Answer.YES) return b.skip("Skipped by the person");
            reporter.startForResult(viewPdf);
            Answer pdfOpened = reporter.ask(Prompt.question(context.getString(R.string.preview_pdf_question)).build());
            b.metric("pdf_opened", pdfOpened.name().toLowerCase(java.util.Locale.ROOT));

            // The PNG: marked up with the pen, then Done writes the markup back.
            Intent viewPng = view(context, png, "image/png", b, "png_handlers");
            String before = MediaFiles.digest(context, png).sha256;
            Answer markup = reporter.ask(Prompt.action(context.getString(R.string.preview_png_prompt), R.string.answer_start).build());
            String outcome;
            Answer pngOpened = Answer.SKIP;
            if (markup == Answer.YES) {
                reporter.startForResult(viewPng);
                // Quick Look writes the file as it closes, and the viewer may
                // also return at once: wait for the file to change, or for Done.
                PromptHandle wait = reporter.show(Prompt.action(context.getString(R.string.preview_png_wait),
                        R.string.answer_done).build());
                String after;
                while (true) {
                    Answer waited = wait.await(1000);
                    try {
                        after = MediaFiles.digest(context, png).sha256;
                    } catch (IOException | SecurityException e) {
                        after = "unreadable: " + e.getMessage();
                    }
                    if (!after.equals(before) || waited != null) break;
                }
                wait.complete(Answer.EVENT);
                b.metric("png_sha256_before", before).metric("png_sha256_after", after);
                if (after.startsWith("unreadable")) {
                    outcome = "unreadable";
                } else if (!after.equals(before)) {
                    outcome = "changed";
                    pngOpened = Answer.YES;
                } else {
                    pngOpened = reporter.ask(Prompt.question(context.getString(R.string.preview_png_opened_question)).build());
                    Answer drew = pngOpened == Answer.YES
                            ? reporter.ask(Prompt.question(context.getString(R.string.preview_png_drew_question)).build()) : Answer.SKIP;
                    outcome = drew == Answer.YES ? "unchanged after markup" : "markup not tried";
                }
            } else {
                outcome = "skipped";
            }
            b.metric("png_opened", pngOpened.name().toLowerCase(java.util.Locale.ROOT)).metric("png_markup", outcome);
            b.key("PDF " + pdfOpened.name().toLowerCase(java.util.Locale.ROOT) + " · markup " + outcome);

            if (pdfOpened == Answer.NO || pngOpened == Answer.NO) {
                return b.fail("Quick Look did not open " + (pdfOpened == Answer.NO ? "the PDF" : "the picture"));
            }
            if (outcome.equals("unreadable")) return b.fail("After the markup, DeviceChecker could no longer read its picture");
            if (outcome.equals("unchanged after markup")) return b.fail("The markup was not written back to the picture");
            if (outcome.equals("changed") && pdfOpened == Answer.YES) {
                return b.pass("Quick Look opened the PDF and the picture, and the markup was written back to the file");
            }
            if (pdfOpened == Answer.SKIP && !outcome.equals("changed")) return b.skip("Skipped by the person");
            return b.warn("Partly checked: PDF " + pdfOpened.name().toLowerCase(java.util.Locale.ROOT) + ", picture markup " + outcome);
        } finally {
            MediaFiles.delete(context, pdf);
            MediaFiles.delete(context, png);
        }
    }

    /** ACTION_VIEW for the file, sent to iDroid's Quick Look handler when it is there. */
    private static Intent view(Context context, Uri uri, String mime, Result.Builder b, String metric) {
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        List<ResolveInfo> handlers = Intents.handlers(context, view);
        b.metric(metric, Intents.describe(handlers));
        Intents.preferHost(view, handlers);
        return view;
    }

    private static byte[] pdf(String token) throws IOException {
        PdfDocument document = new PdfDocument();
        try {
            PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(595, 842, 1).create());
            Canvas canvas = page.getCanvas();
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.rgb(21, 101, 192));
            canvas.drawRect(48, 48, 547, 200, paint);
            paint.setColor(Color.WHITE);
            paint.setTextSize(36);
            canvas.drawText("DeviceChecker", 72, 120, paint);
            paint.setTextSize(24);
            canvas.drawText("Quick Look test " + token, 72, 170, paint);
            paint.setColor(Color.BLACK);
            paint.setTextSize(16);
            canvas.drawText("If you can read this in iOS Quick Look, the PDF opened.", 48, 260, paint);
            document.finishPage(page);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.writeTo(out);
            return out.toByteArray();
        } finally {
            document.close();
        }
    }

    private static byte[] png(String token) {
        Bitmap bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.rgb(0, 137, 123));
        canvas.drawCircle(400, 260, 160, paint);
        paint.setColor(Color.BLACK);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(44);
        canvas.drawText("Draw on me · " + token, 400, 540, paint);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        bitmap.recycle();
        return out.toByteArray();
    }
}

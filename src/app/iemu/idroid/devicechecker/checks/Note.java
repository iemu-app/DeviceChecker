// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.widget.EditText;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.ScreenTask;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * A line the person writes about a problem they saw, kept with the result
 * and in the copied results. Empty when they write nothing or skip it.
 */
final class Note {
    private Note() {
    }

    static String ask(Reporter reporter) throws Exception {
        final CompletableFuture<String> text = new CompletableFuture<>();
        final AlertDialog dialog = reporter.onScreen(new ScreenTask<AlertDialog>() {
            @Override
            public AlertDialog run(Activity activity) {
                final EditText field = new EditText(activity);
                field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                field.setMinLines(2);
                DialogInterface.OnClickListener listener = new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        text.complete(which == DialogInterface.BUTTON_POSITIVE ? field.getText().toString().trim() : "");
                    }
                };
                AlertDialog shown = new AlertDialog.Builder(activity).setTitle(R.string.note_title)
                        .setMessage(R.string.note_message).setView(field).setCancelable(false)
                        .setPositiveButton(R.string.note_save, listener)
                        .setNegativeButton(R.string.answer_skip, listener)
                        .show();
                field.requestFocus();
                return shown;
            }
        });
        try {
            return text.get();
        } catch (ExecutionException e) {
            return "";
        } finally {
            reporter.post(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    dialog.dismiss();
                    return null;
                }
            });
        }
    }
}

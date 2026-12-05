// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.os.CancellationSignal;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

/**
 * The iOS keyboard's delete key: the person types a word, deletes the last
 * three letters one at a time and types one more. The iOS keyboard selects
 * the letter before the caret before it deletes it, so a mirror that turns
 * that selection into the wrong caret move deletes the wrong letters.
 */
public final class KeyboardDeleteCheck extends Check {
    static final String EXPECTED = "abcdx";

    public KeyboardDeleteCheck() {
        super("build_keyboard_delete", Section.BUILD, R.string.check_build_keyboard_delete,
                R.string.check_build_keyboard_delete_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        final PromptHandle[] prompt = new PromptHandle[1];
        final EditText[] holder = new EditText[1];
        reporter.showStage(new ScreenTask<View>() {
            @Override
            public View run(Activity activity) {
                int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
                LinearLayout stage = new LinearLayout(activity);
                stage.setOrientation(LinearLayout.VERTICAL);
                stage.setPadding(pad, pad, pad, pad);
                TextView steps = new TextView(activity);
                steps.setText(activity.getString(R.string.build_keyboard_delete_steps));
                steps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                stage.addView(steps);
                final EditText edit = new EditText(activity);
                edit.setSingleLine(true);
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                edit.setImeOptions(EditorInfo.IME_ACTION_DONE);
                edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
                edit.addTextChangedListener(new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                    }

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                    }

                    @Override
                    public void afterTextChanged(Editable s) {
                        if (EXPECTED.equals(s.toString()) && prompt[0] != null) prompt[0].complete(Answer.EVENT);
                    }
                });
                stage.addView(edit, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                holder[0] = edit;
                return stage;
            }
        });
        final EditText field = holder[0];
        String typed;
        Answer answer;
        try {
            prompt[0] = reporter.show(Prompt.action(context.getString(R.string.build_keyboard_delete_prompt),
                    R.string.answer_done).build());
            if (prompt[0].answer() == null) reporter.onScreen(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    field.requestFocus();
                    activity.getWindow().getInsetsController().show(WindowInsets.Type.ime());
                    return null;
                }
            });
            answer = prompt[0].await();
            typed = reporter.onScreen(new ScreenTask<String>() {
                @Override
                public String run(Activity activity) {
                    return field.getText().toString();
                }
            });
        } finally {
            reporter.post(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    activity.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
                    field.clearFocus();
                    return null;
                }
            });
        }
        if (answer == Answer.SKIP) return b.skip("Skipped by the person");
        b.metric("typed", Fmt.quote(typed)).metric("expected", Fmt.quote(EXPECTED));
        b.key(EXPECTED.equals(typed) ? "exact" : Fmt.quote(typed));
        if (!EXPECTED.equals(typed)) {
            return b.fail("abcdefg, three deletes and x gave " + Fmt.quote(typed) + ", expected " + Fmt.quote(EXPECTED));
        }
        return b.pass("abcdefg, three deletes and x gave " + Fmt.quote(EXPECTED) + ": each delete removed the letter before the caret");
    }
}

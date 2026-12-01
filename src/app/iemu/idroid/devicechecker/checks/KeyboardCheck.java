// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.CancellationSignal;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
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
import app.iemu.idroid.devicechecker.util.SystemSettings;

/**
 * The iOS keyboard as Android's input method: the person types a phrase with
 * Latin letters, Chinese and digits, which must arrive exactly. While the
 * keyboard is up, Android's IME insets should report its height and the field
 * should stay above it.
 */
public final class KeyboardCheck extends Check {
    static final String PHRASE = "iDroid 測試 123";

    public KeyboardCheck() {
        super("keyboard", Section.IOS, R.string.check_keyboard, R.string.check_keyboard_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        b.metric("default_input_method", SystemSettings.secure(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD));
        InputMethodManager imm = context.getSystemService(InputMethodManager.class);
        if (Build.VERSION.SDK_INT >= 34) {
            InputMethodInfo current = imm.getCurrentInputMethodInfo();
            b.metric("current_input_method", current == null ? "none" : current.getId());
        }
        StringBuilder enabled = new StringBuilder();
        for (InputMethodInfo info : imm.getEnabledInputMethodList()) enabled.append(enabled.length() == 0 ? "" : ", ").append(info.getId());
        b.metric("enabled_input_methods", enabled.toString());

        final PromptHandle[] prompt = new PromptHandle[1];
        final EditText[] holder = new EditText[1];
        reporter.showStage(new ScreenTask<View>() {
            @Override
            public View run(Activity activity) {
                int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
                LinearLayout stage = new LinearLayout(activity);
                stage.setOrientation(LinearLayout.VERTICAL);
                stage.setPadding(pad, pad, pad, pad);
                TextView label = new TextView(activity);
                label.setText(activity.getString(R.string.keyboard_phrase_label));
                stage.addView(label);
                TextView phrase = new TextView(activity);
                phrase.setText(PHRASE);
                phrase.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
                phrase.setTextIsSelectable(false);
                stage.addView(phrase);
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
                        if (PHRASE.equals(s.toString()) && prompt[0] != null) prompt[0].complete(Answer.EVENT);
                    }
                });
                stage.addView(edit, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                holder[0] = edit;
                return stage;
            }
        });
        final EditText field = holder[0];
        int maxIme = 0;
        boolean everCovered = false;
        String typed;
        try {
            prompt[0] = reporter.show(Prompt.action(context.getString(R.string.keyboard_prompt), R.string.answer_done).build());
            // An automated run has answered already: no keyboard for nobody.
            if (prompt[0].answer() == null) reporter.onScreen(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    field.requestFocus();
                    activity.getWindow().getInsetsController().show(WindowInsets.Type.ime());
                    return null;
                }
            });
            Answer answer;
            while ((answer = prompt[0].await(300)) == null) {
                int[] state = reporter.onScreen(new ScreenTask<int[]>() {
                    @Override
                    public int[] run(Activity activity) {
                        View decor = activity.getWindow().getDecorView();
                        WindowInsets insets = decor.getRootWindowInsets();
                        int ime = insets == null || !insets.isVisible(WindowInsets.Type.ime()) ? 0
                                : insets.getInsets(WindowInsets.Type.ime()).bottom;
                        int[] location = new int[2];
                        field.getLocationInWindow(location);
                        int bottom = location[1] + field.getHeight();
                        return new int[] {ime, bottom <= decor.getHeight() - ime ? 1 : 0};
                    }
                });
                if (state[0] > 0) {
                    maxIme = Math.max(maxIme, state[0]);
                    if (state[1] == 0) everCovered = true;
                }
                final String now = reporter.onScreen(new ScreenTask<String>() {
                    @Override
                    public String run(Activity activity) {
                        return field.getText().toString();
                    }
                });
                prompt[0].setLive(context.getString(R.string.keyboard_live,
                        state[0] > 0 ? state[0] + " px" : context.getString(R.string.value_hidden),
                        context.getString(state[0] == 0 ? R.string.value_unknown : state[1] == 1 ? R.string.value_yes : R.string.value_no),
                        now));
            }
            typed = reporter.onScreen(new ScreenTask<String>() {
                @Override
                public String run(Activity activity) {
                    return field.getText().toString();
                }
            });
            if (answer == Answer.SKIP) return b.skip("Skipped by the person");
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
        b.metric("typed", Fmt.quote(typed)).metric("expected", Fmt.quote(PHRASE))
                .metric("ime_inset_max_px", maxIme)
                .metric("field_above_keyboard", maxIme == 0 ? "keyboard height not reported" : everCovered ? "covered at times" : "yes");
        StringBuilder points = new StringBuilder();
        for (int i = 0; i < typed.length(); ) {
            int cp = typed.codePointAt(i);
            points.append(points.length() == 0 ? "" : " ").append(String.format(java.util.Locale.ROOT, "U+%04X", cp));
            i += Character.charCount(cp);
        }
        b.line("Typed code points: " + points);
        b.key(PHRASE.equals(typed) ? "exact" : "differs");
        if (!PHRASE.equals(typed)) return b.fail("Typed " + Fmt.quote(typed) + ", expected " + Fmt.quote(PHRASE));
        String insets = maxIme == 0 ? "; Android saw no keyboard height (IME insets)"
                : everCovered ? "; the keyboard covered the field at times" : "; the field stayed above the " + maxIme + " px keyboard";
        if (maxIme == 0 || everCovered) return b.warn("The phrase arrived exactly" + insets);
        return b.pass("The phrase arrived exactly" + insets);
    }
}

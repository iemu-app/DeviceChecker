// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;

/**
 * One item of this build's device test that only the person can judge: what
 * to do and look at, then Yes or No. A No asks for a line about what went
 * wrong.
 */
public final class BuildQuestionCheck extends Check {
    private final int mQuestion;
    private final int mHint;
    private final String mYes;
    private final String mNo;

    /**
     * @param question what the person does and judges
     * @param hint how to do it, or 0
     * @param yes the report's summary for Yes
     * @param no the report's summary for No
     */
    public BuildQuestionCheck(String id, int title, int description, int question, int hint, String yes, String no) {
        super(id, Section.BUILD, title, description, Kind.MANUAL);
        mQuestion = question;
        mHint = hint;
        mYes = yes;
        mNo = no;
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Prompt.Builder prompt = Prompt.question(context.getString(mQuestion));
        if (mHint != 0) prompt.hint(context.getString(mHint));
        Answer answer = reporter.ask(prompt.build());
        Result.Builder b = Result.builder();
        if (answer == Answer.NO) b.metric("note", Note.ask(reporter));
        return answered(answer, b, mYes, mNo);
    }

    /** The checks of this build's test that are a question each. */
    public static BuildQuestionCheck look() {
        return new BuildQuestionCheck("build_look", R.string.check_build_look, R.string.check_build_look_desc,
                R.string.build_look_question, R.string.build_look_hint,
                "The new look is consistent and readable in light and dark",
                "Something in the new look is wrong");
    }

    public static BuildQuestionCheck sideKeys() {
        return new BuildQuestionCheck("build_side_keys", R.string.check_build_side_keys,
                R.string.check_build_side_keys_desc, R.string.build_side_keys_question, R.string.build_side_keys_hint,
                "The side keys close on a touch anywhere else and stay open for their own buttons",
                "The side keys did not close, or closed on their own buttons");
    }

    public static BuildQuestionCheck voiceOverApps() {
        return new BuildQuestionCheck("build_voiceover_apps", R.string.check_build_voiceover_apps,
                R.string.check_build_voiceover_apps_desc, R.string.build_voiceover_apps_question,
                R.string.build_voiceover_apps_hint,
                "VoiceOver reads and operates Android's controls, web pages and Direct Touch",
                "Something did not work with VoiceOver");
    }

    public static BuildQuestionCheck captures() {
        return new BuildQuestionCheck("build_captures", R.string.check_build_captures,
                R.string.check_build_captures_desc, R.string.build_captures_question, R.string.build_captures_hint,
                "Screenshots and screen recordings show Home, web pages and the keyboard's placeholder",
                "A screenshot or recording missed what iDroid draws");
    }

    public static BuildQuestionCheck dailyUse() {
        return new BuildQuestionCheck("build_daily_use", R.string.check_build_daily_use,
                R.string.check_build_daily_use_desc, R.string.build_daily_use_question, R.string.build_daily_use_hint,
                "Ten to fifteen minutes of use, the background and sound went well",
                "Something went wrong in everyday use");
    }

    public static BuildQuestionCheck arm32() {
        return new BuildQuestionCheck("build_arm32", R.string.check_build_arm32, R.string.check_build_arm32_desc,
                R.string.build_arm32_question, R.string.build_arm32_hint,
                "A 32-bit-only app installs, runs, rotates and starts again",
                "A 32-bit-only app failed");
    }

    public static BuildQuestionCheck cellular() {
        return new BuildQuestionCheck("build_cellular", R.string.check_build_cellular,
                R.string.check_build_cellular_desc, R.string.build_cellular_question, R.string.build_cellular_hint,
                "Cellular data, the switch back to Wi-Fi and Airplane Mode behave",
                "Cellular data, the switch back or Airplane Mode went wrong");
    }

    public static BuildQuestionCheck cards() {
        return new BuildQuestionCheck("build_cards", R.string.check_build_cards, R.string.check_build_cards_desc,
                R.string.build_cards_question, 0,
                "The app runs under the cards, a tap beside goes Home and a second swipe reaches iOS",
                "The cards or the swipe to iOS went wrong");
    }

    public static BuildQuestionCheck filesSync() {
        return new BuildQuestionCheck("build_files_sync", R.string.check_build_files_sync,
                R.string.check_build_files_sync_desc, R.string.build_files_sync_question,
                R.string.build_files_sync_hint,
                "A rename and a new content in the Files app show in Android at once",
                "Android showed an old name or old content");
    }
}

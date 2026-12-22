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
 * One item of the device test that only the person can judge: what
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

    // The guided run's steps that are a question each.

    public static BuildQuestionCheck dailyUse() {
        return new BuildQuestionCheck("build_daily_use", R.string.check_build_daily_use,
                R.string.check_build_daily_use_desc, R.string.build_daily_use_question, R.string.build_daily_use_hint,
                "Ten to fifteen minutes of use, the background and sound went well",
                "Something went wrong in everyday use");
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
}

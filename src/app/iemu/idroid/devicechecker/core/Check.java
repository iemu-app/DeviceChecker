// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import android.content.Context;
import android.os.CancellationSignal;

/**
 * One check. A new check is one subclass under checks/ plus one line in
 * Checks.all(); the list, the runner and the report need nothing else.
 */
public abstract class Check {
    protected static final String[] NO_PERMISSIONS = new String[0];

    private final String mId;
    private final Section mSection;
    private final int mTitle;
    private final int mDescription;
    private final Kind mKind;

    /**
     * @param id stable name in the report, in saved results and for automation
     * @param kind how much of the check needs the person
     */
    protected Check(String id, Section section, int title, int description, Kind kind) {
        mId = id;
        mSection = section;
        mTitle = title;
        mDescription = description;
        mKind = kind;
    }

    public final String id() {
        return mId;
    }

    public final Section section() {
        return mSection;
    }

    /** String resource of the title; the report reads it in English. */
    public final int title() {
        return mTitle;
    }

    public final int description() {
        return mDescription;
    }

    public final Kind kind() {
        return mKind;
    }

    /**
     * Whether "auto" and "all" run it. False for a check that is started by
     * its id only, as a test player for a host-side regression test is.
     */
    public boolean inBatch() {
        return true;
    }

    /** Whether the person judges the result. */
    public final boolean manual() {
        return mKind == Kind.MANUAL;
    }

    /**
     * The runtime permissions to ask for when the check starts, never earlier.
     * The check is skipped when none of them is granted; it may still look at
     * which ones are.
     */
    public String[] permissions() {
        return NO_PERMISSIONS;
    }

    /**
     * Runs on DeviceChecker's worker thread. The check stops soon after the
     * signal is cancelled; blocking calls on the reporter then throw
     * InterruptedException, which the runner records as a cancelled check.
     * Any other exception is recorded as a failure with its stack trace.
     */
    public abstract Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception;

    /** The usual verdict of a question the person answered. */
    protected static Result answered(Answer answer, Result.Builder result, String yes, String no) {
        result.metric("answer", answer.name().toLowerCase(java.util.Locale.ROOT));
        if (answer == Answer.YES) return result.pass(yes);
        if (answer == Answer.NO) return result.fail(no);
        return result.skip("Skipped by the person");
    }
}

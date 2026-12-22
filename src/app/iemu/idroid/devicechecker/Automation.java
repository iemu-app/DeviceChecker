// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.content.Context;
import android.util.Log;

import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.report.Report;
import app.iemu.idroid.devicechecker.report.ReportBuilder;
import app.iemu.idroid.devicechecker.report.ReportFiles;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs from adb, for regression tests:
 *
 *   am start -n app.iemu.idroid.devicechecker/.MainActivity --es run IDS [--ez clear true]
 *
 * IDS is a comma list of check ids, "auto" (every automatic check) or "all".
 * Prompts are answered Skip at once and permissions are never requested. Each
 * check logs START and RESULT lines under the tag DeviceChecker, and the run
 * ends with the report written as usual and a DONE line.
 *
 * With --ez driven true a computer plays the person (tools/device.py): each
 * prompt is shown and logged as "PROMPT ID ANSWERS TEXT", with the answers it
 * takes as a comma list, and waits for one of them:
 *
 *   am start -n app.iemu.idroid.devicechecker/.MainActivity --es answer ANSWER
 */
final class Automation {
    static final String TAG = "DeviceChecker";
    static final String EXTRA_RUN = "run";
    static final String EXTRA_CLEAR = "clear";
    static final String EXTRA_DRIVEN = "driven";
    static final String EXTRA_ANSWER = "answer";

    private Automation() {
    }

    /** The entries the spec names, in its order; unknown ids are logged and left out. */
    static List<Session.Entry> resolve(List<Session.Entry> entries, String spec) {
        List<Session.Entry> queue = new ArrayList<>();
        String trimmed = spec.trim();
        if (trimmed.equals("all")) {
            for (Session.Entry entry : entries) if (entry.check.inBatch()) queue.add(entry);
            return queue;
        }
        if (trimmed.equals("auto")) {
            for (Session.Entry entry : entries) {
                if (entry.check.kind() == Kind.AUTOMATIC && entry.check.inBatch()) queue.add(entry);
            }
            return queue;
        }
        for (String id : trimmed.split(",")) {
            id = id.trim();
            if (id.isEmpty()) continue;
            Session.Entry found = null;
            for (Session.Entry entry : entries) if (entry.check.id().equals(id)) found = entry;
            if (found == null) Log.e(TAG, "ERROR unknown check id: " + id);
            else queue.add(found);
        }
        return queue;
    }

    static void started(Check check) {
        Log.i(TAG, "START " + check.id());
    }

    /** A driven run's prompt, once it can be answered. */
    static void asked(Check check, Prompt prompt) {
        StringBuilder answers = new StringBuilder();
        if (prompt.yes != 0) answers.append(",yes");
        if (prompt.no != 0) answers.append(",no");
        if (prompt.again != 0) answers.append(",again");
        if (prompt.skip != 0) answers.append(",skip");
        Log.i(TAG, "PROMPT " + check.id() + " " + (answers.length() == 0 ? "none" : answers.substring(1)) + " "
                + prompt.text.toString().replace('\n', ' ').replace('\r', ' '));
    }

    /** adb's answer to the open prompt. */
    static void answer(Session session, String name) {
        for (Answer answer : new Answer[] {Answer.YES, Answer.NO, Answer.AGAIN, Answer.SKIP}) {
            if (!answer.name().equalsIgnoreCase(name)) continue;
            if (session.asking()) session.answer(answer);
            else Log.e(TAG, "ERROR no prompt is open; ignored answer=" + name);
            return;
        }
        Log.e(TAG, "ERROR unknown answer: " + name);
    }

    static void finished(Check check, Result result) {
        Log.i(TAG, "RESULT " + check.id() + " " + result.status.report + " " + result.durationMs + " "
                + result.summary.replace('\n', ' ').replace('\r', ' '));
    }

    static void crashed(Check check, Throwable t) {
        Log.e(TAG, "ERROR " + check.id() + " threw", t);
    }

    /** After an automated run: the report as the Report screen writes it, then DONE with this run's counts. */
    static void done(final Context context, final List<Session.Entry> entries, final List<Result> results,
                     final boolean stopped) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                int pass = 0;
                int warn = 0;
                int fail = 0;
                int skip = 0;
                for (Result result : results) {
                    switch (result.status) {
                        case PASS:
                        case INFO: pass++; break;
                        case WARN: warn++; break;
                        case FAIL: fail++; break;
                        default: skip++; break;
                    }
                }
                if (stopped) Log.w(TAG, "STOPPED after " + results.size() + " checks");
                String path;
                try {
                    Report report = ReportBuilder.build(context, entries);
                    path = ReportFiles.save(context, report).markdownPath;
                } catch (Exception e) {
                    Log.e(TAG, "ERROR the report could not be written", e);
                    path = "none";
                }
                Log.i(TAG, "DONE pass=" + pass + " warn=" + warn + " fail=" + fail + " skip=" + skip + " report=" + path);
            }
        }, "DeviceChecker automation report").start();
    }
}

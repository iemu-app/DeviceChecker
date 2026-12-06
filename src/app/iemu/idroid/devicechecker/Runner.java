// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import android.view.View;

import app.iemu.idroid.devicechecker.core.ActivityResult;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Status;
import app.iemu.idroid.devicechecker.guide.Guide;
import app.iemu.idroid.devicechecker.guide.Needs;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * Runs checks one after another on its own thread and is their Reporter.
 * Stopping cancels the current check's signal and interrupts the thread, so a
 * check waiting on the person or the system stops at once. An automated run
 * (Automation) answers every prompt Skip at once and asks for no permission.
 */
final class Runner implements Reporter {
    private final Session mSession;
    private final List<Session.Entry> mQueue;
    private final boolean mAutomated;
    /** A guided run (Guide): it stops before a group the boot's settings do not suit. */
    private final boolean mGuided;
    private final List<Result> mResults = new ArrayList<>();
    private final Thread mThread;
    /** Prompts automation answered for the current check. */
    private volatile int mAutoAnswers;
    private volatile boolean mCancelled;
    private volatile CancellationSignal mSignal;
    private volatile Session.Entry mCurrent;
    private volatile int mIndex;

    private final PromptHandle.Callback mPromptCallback = new PromptHandle.Callback() {
        @Override
        public void changed(final PromptHandle handle) {
            mSession.post(new Runnable() {
                @Override
                public void run() {
                    mSession.promptChanged(handle);
                }
            });
        }

        @Override
        public void done(final PromptHandle handle) {
            mSession.post(new Runnable() {
                @Override
                public void run() {
                    mSession.promptDone(handle);
                }
            });
        }
    };

    Runner(Session session, List<Session.Entry> queue, boolean automated, boolean guided) {
        mSession = session;
        mQueue = new ArrayList<>(queue);
        mAutomated = automated;
        mGuided = guided;
        mThread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "DeviceChecker run");
    }

    void start() {
        mThread.start();
    }

    void cancel() {
        mCancelled = true;
        CancellationSignal signal = mSignal;
        if (signal != null) signal.cancel();
        mThread.interrupt();
    }

    Session.Entry current() {
        return mCurrent;
    }

    int index() {
        return mIndex;
    }

    int size() {
        return mQueue.size();
    }

    boolean automated() {
        return mAutomated;
    }

    boolean wasCancelled() {
        return mCancelled;
    }

    List<Session.Entry> queue() {
        return mQueue;
    }

    /** The results of this run so far, in order; read once the run has finished. */
    List<Result> results() {
        synchronized (mResults) {
            return new ArrayList<>(mResults);
        }
    }

    private void loop() {
        try {
            Needs skipped = null;
            // The group whose Root setting the person vouched for: its steps run without asking again.
            Needs vouched = null;
            for (int i = 0; i < mQueue.size() && !mCancelled; i++) {
                mIndex = i;
                Session.Entry entry = mQueue.get(i);
                if (mGuided) {
                    Needs needs = Guide.needs(entry.check.id());
                    Guide.Fit fit;
                    try {
                        fit = needs == null || needs == vouched ? Guide.Fit.MET
                                : Guide.fit(mSession.context(), mSession.store(), needs);
                    } catch (InterruptedException e) {
                        break;
                    }
                    if (fit != Guide.Fit.MET) {
                        if (needs != skipped) {
                            Decision decision = askGroup(entry, needs, fit);
                            if (decision == Decision.STOP) break;
                            if (decision == Decision.GO_ON) {
                                vouched = needs;
                                runOne(entry);
                                continue;
                            }
                            skipped = needs;
                        }
                        mSession.record(entry.check.id(), Result.builder()
                                .line(Guide.instructions(mSession.context(), needs).toString())
                                .skip("Skipped by the person: this step needs other iDroid settings (this boot: "
                                        + Guide.seen(mSession.context(), mSession.store()) + ")")
                                .withTiming(0, System.currentTimeMillis()));
                        continue;
                    }
                }
                runOne(entry);
            }
        } finally {
            mCurrent = null;
            mSession.post(new Runnable() {
                @Override
                public void run() {
                    mSession.runFinished(Runner.this);
                }
            });
        }
    }

    private void runOne(final Session.Entry entry) {
        CancellationSignal signal = new CancellationSignal();
        mSignal = signal;
        if (mCancelled) signal.cancel();
        mCurrent = entry;
        mSession.post(new Runnable() {
            @Override
            public void run() {
                entry.progress = null;
                mSession.setStatus(entry, Status.RUNNING);
            }
        });
        Automation.started(entry.check);
        mAutoAnswers = 0;
        long start = SystemClock.elapsedRealtime();
        Result result;
        try {
            // A stale interrupt from the last check goes; a Stop just now still counts.
            Thread.interrupted();
            if (mCancelled) throw new InterruptedException();
            result = permissionsDenied(entry.check.permissions());
            if (result == null) result = entry.check.run(mSession.context(), this, signal);
            if (result == null) result = Result.builder().fail("The check returned no result");
        } catch (InterruptedException | OperationCanceledException | CancellationException e) {
            result = cancelled();
        } catch (Throwable t) {
            if (!mCancelled) Automation.crashed(entry.check, t);
            result = mCancelled ? cancelled() : crashed(t);
        }
        if (mAutomated && mAutoAnswers > 0 && result.status == Status.SKIP) {
            result = result.withSummary("Needs a person: skipped by automation",
                    "Automation answered " + mAutoAnswers + " prompt(s) with Skip.");
        }
        mSession.post(new Runnable() {
            @Override
            public void run() {
                mSession.endCheck();
            }
        });
        Thread.interrupted();
        Result timed = result.withTiming(SystemClock.elapsedRealtime() - start, System.currentTimeMillis());
        mSession.record(entry.check.id(), timed);
        synchronized (mResults) {
            mResults.add(timed);
        }
        Automation.finished(entry.check, timed);
    }

    /** What the person does about a group the boot does not suit. */
    private enum Decision {
        /** They restart with the group's settings (or the run was stopped): this run ends. */
        STOP,
        /** They skip the group. */
        SKIP,
        /** They say this start has the group's Root setting, which su cannot tell yet: the group runs. */
        GO_ON
    }

    /**
     * Tells the person which iDroid settings the next group needs. When only
     * the Root setting is in doubt they may also say this start has it, and
     * the group's own Root steps check it.
     */
    private Decision askGroup(final Session.Entry entry, Needs needs, Guide.Fit fit) {
        mCurrent = entry;
        mSession.post(new Runnable() {
            @Override
            public void run() {
                mSession.setStatus(entry, Status.WAITING);
            }
        });
        Prompt prompt;
        if (fit == Guide.Fit.ROOT_UNKNOWN) {
            prompt = Prompt.action(Guide.rootQuestion(mSession.context(), needs),
                    Boolean.TRUE.equals(needs.root) ? R.string.guide_root_is_on : R.string.guide_root_is_off)
                    .no(R.string.guide_later).skip(R.string.guide_skip_group).build();
        } else {
            prompt = Prompt.action(Guide.instructions(mSession.context(), needs), R.string.guide_later)
                    .skip(R.string.guide_skip_group).build();
        }
        Answer answer;
        try {
            answer = ask(prompt);
        } catch (InterruptedException e) {
            answer = null;
        }
        final Decision decision = mCancelled || answer == null ? Decision.STOP
                : answer == Answer.SKIP ? Decision.SKIP
                : answer == Answer.YES && fit == Guide.Fit.ROOT_UNKNOWN ? Decision.GO_ON : Decision.STOP;
        mSession.post(new Runnable() {
            @Override
            public void run() {
                mSession.endCheck();
                if (decision == Decision.STOP) {
                    mSession.setStatus(entry, entry.result == null ? Status.NOT_RUN : entry.result.status);
                }
            }
        });
        Thread.interrupted();
        return decision;
    }

    /** A SKIP result when none of the check's permissions is granted; null otherwise. */
    private Result permissionsDenied(String[] permissions) throws Exception {
        if (permissions.length == 0) return null;
        List<String> denied = request(permissions);
        if (denied.size() < permissions.length) return null;
        Result.Builder result = Result.builder();
        StringBuilder names = new StringBuilder();
        for (String permission : denied) {
            String name = permission.substring(permission.lastIndexOf('.') + 1);
            names.append(names.length() == 0 ? "" : ", ").append(name);
        }
        result.metric("denied", names.toString());
        if (mAutomated) {
            result.line("Automation asks for no permission; grant it first (adb shell pm grant app.iemu.idroid.devicechecker PERMISSION).");
            return result.skip("Permission not granted: " + names);
        }
        result.line("Allow it in Settings > Apps > DeviceChecker > Permissions, then run the check again.");
        return result.skip("Permission denied: " + names);
    }

    private Result cancelled() {
        return Result.builder().skip("Cancelled");
    }

    private static Result crashed(Throwable t) {
        StringWriter trace = new StringWriter();
        t.printStackTrace(new PrintWriter(trace));
        return Result.builder().line(trace.toString().trim()).fail("Error: " + app.iemu.idroid.devicechecker.util.Errors.describe(t));
    }

    // Reporter.

    @Override
    public void progress(final CharSequence text) {
        final Session.Entry entry = mCurrent;
        if (entry == null) return;
        mSession.post(new Runnable() {
            @Override
            public void run() {
                mSession.setProgress(entry, text);
            }
        });
    }

    @Override
    public Answer ask(Prompt prompt) throws InterruptedException {
        PromptHandle handle = show(prompt);
        try {
            return handle.await();
        } finally {
            handle.complete(Answer.SKIP);
        }
    }

    @Override
    public PromptHandle show(Prompt prompt) {
        final PromptHandle handle = new PromptHandle(prompt, mPromptCallback);
        if (mAutomated) {
            // Nobody is there to answer: the prompt ends before it is shown.
            mAutoAnswers++;
            handle.complete(Answer.SKIP);
            return handle;
        }
        final Session.Entry entry = mCurrent;
        mSession.post(new Runnable() {
            @Override
            public void run() {
                mSession.showPrompt(handle, entry);
            }
        });
        return handle;
    }

    @Override
    public Answer askInDialog(final CharSequence question) throws Exception {
        if (mAutomated) {
            mAutoAnswers++;
            return Answer.SKIP;
        }
        final CompletableFuture<Answer> answer = new CompletableFuture<>();
        final AlertDialog dialog = onScreen(new ScreenTask<AlertDialog>() {
            @Override
            public AlertDialog run(Activity activity) {
                DialogInterface.OnClickListener listener = new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        answer.complete(which == DialogInterface.BUTTON_POSITIVE ? Answer.YES
                                : which == DialogInterface.BUTTON_NEGATIVE ? Answer.NO : Answer.SKIP);
                    }
                };
                return new AlertDialog.Builder(activity).setMessage(question).setCancelable(false)
                        .setPositiveButton(R.string.answer_yes, listener)
                        .setNegativeButton(R.string.answer_no, listener)
                        .setNeutralButton(R.string.answer_skip, listener)
                        .show();
            }
        });
        try {
            return get(answer);
        } finally {
            mSession.post(new Runnable() {
                @Override
                public void run() {
                    dialog.dismiss();
                }
            });
        }
    }

    @Override
    public <T> T onScreen(final ScreenTask<T> task) throws Exception {
        final CompletableFuture<T> result = new CompletableFuture<>();
        mSession.post(new Runnable() {
            @Override
            public void run() {
                Activity activity = mSession.activity();
                if (activity == null) {
                    result.completeExceptionally(new IllegalStateException("DeviceChecker's screen is not open"));
                    return;
                }
                try {
                    result.complete(task.run(activity));
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                }
            }
        });
        return get(result);
    }

    @Override
    public void post(final ScreenTask<?> task) {
        mSession.post(new Runnable() {
            @Override
            public void run() {
                Activity activity = mSession.activity();
                if (activity == null) return;
                try {
                    task.run(activity);
                } catch (Exception ignored) {
                    // Clean-up that fails leaves nothing worse behind.
                }
            }
        });
    }

    @Override
    public <V extends View> V showStage(final ScreenTask<V> factory) throws Exception {
        return onScreen(new ScreenTask<V>() {
            @Override
            public V run(Activity activity) throws Exception {
                V view = factory.run(activity);
                mSession.showStage(view);
                return view;
            }
        });
    }

    @Override
    public void hideStage() {
        mSession.post(new Runnable() {
            @Override
            public void run() {
                mSession.hideStage();
            }
        });
    }

    @Override
    public List<String> request(String... permissions) throws Exception {
        final List<String> missing = new ArrayList<>();
        for (String permission : permissions) {
            if (mSession.context().checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        if (!missing.isEmpty() && !mAutomated) {
            final CompletableFuture<ActivityResult> done = new CompletableFuture<>();
            onScreen(new ScreenTask<Void>() {
                @Override
                public Void run(Activity activity) {
                    int code = mSession.register(done);
                    activity.requestPermissions(missing.toArray(new String[0]), code);
                    return null;
                }
            });
            get(done);
        }
        List<String> denied = new ArrayList<>();
        for (String permission : permissions) {
            if (mSession.context().checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                denied.add(permission);
            }
        }
        return denied;
    }

    @Override
    public ActivityResult startForResult(final Intent intent) throws Exception {
        final CompletableFuture<ActivityResult> done = new CompletableFuture<>();
        onScreen(new ScreenTask<Void>() {
            @Override
            public Void run(Activity activity) {
                int code = mSession.register(done);
                try {
                    activity.startActivityForResult(intent, code);
                } catch (RuntimeException e) {
                    mSession.unregister(code);
                    throw e;
                }
                return null;
            }
        });
        return get(done);
    }

    @Override
    public void startActivity(final Intent intent) throws Exception {
        onScreen(new ScreenTask<Void>() {
            @Override
            public Void run(Activity activity) {
                activity.startActivity(intent);
                return null;
            }
        });
    }

    @Override
    public void sleep(long ms) throws InterruptedException {
        CancellationSignal signal = mSignal;
        if (mCancelled || (signal != null && signal.isCanceled())) throw new InterruptedException();
        Thread.sleep(ms);
    }

    @Override
    public long returns() {
        return mSession.returns();
    }

    @Override
    public long longestPauseMs() {
        return mSession.longestPauseMs();
    }

    /** Waits for a future, interruptibly, and rethrows what it failed with. */
    private static <T> T get(CompletableFuture<T> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw e;
        } catch (InterruptedException e) {
            future.cancel(false);
            throw e;
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.View;

import app.iemu.idroid.devicechecker.checks.BackgroundCheck;
import app.iemu.idroid.devicechecker.checks.ShareInCheck;
import app.iemu.idroid.devicechecker.core.ActivityResult;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Status;
import app.iemu.idroid.devicechecker.guide.Guide;
import app.iemu.idroid.devicechecker.report.ReportBuilder;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The process-wide state: every check's entry, the run in progress, and the
 * screen it uses. The run outlives the activity, so a recreated activity
 * attaches to the same run and shows its open prompt again. All of it is
 * touched on the main thread unless a method says otherwise.
 */
public final class Session {
    /** Told on the main thread whenever an entry or the run changes. */
    public interface Listener {
        void onSessionChanged();
    }

    /** The screen a running check uses: MainActivity. */
    public interface Screen {
        Activity activity();

        void showPrompt(PromptHandle prompt);

        void hidePrompt();

        void showStage(View view);

        void hideStage();
    }

    /** One check in the list; its fields are read on any thread. */
    public static final class Entry {
        public final Check check;
        public volatile Status status = Status.NOT_RUN;
        public volatile CharSequence progress;
        public volatile Result result;

        Entry(Check check) {
            this.check = check;
        }
    }

    private static Session sInstance;

    private final Context mContext;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Store mStore;
    private final List<Entry> mEntries;
    private final List<Listener> mListeners = new ArrayList<>();
    private final SparseArray<CompletableFuture<ActivityResult>> mRequests = new SparseArray<>();
    private final AtomicLong mReturns = new AtomicLong();
    private Screen mScreen;
    private volatile Runner mRunner;
    private Heartbeat mHeartbeat;
    private PromptHandle mPrompt;
    private Entry mPromptEntry;
    private View mStage;
    private int mNextRequest = 1;
    private boolean mChangePosted;
    private boolean mScreenStopped;
    private volatile long mLongestPauseMs;
    private volatile String mNotificationTap;

    public static synchronized Session get(Context context) {
        if (sInstance == null) sInstance = new Session(context.getApplicationContext());
        return sInstance;
    }

    private Session(Context context) {
        mContext = context;
        mStore = new Store(context);
        List<Entry> entries = new ArrayList<>();
        for (Check check : Checks.all()) {
            Entry entry = new Entry(check);
            Result saved = mStore.result(check.id());
            if (saved != null) {
                entry.result = saved;
                entry.status = saved.status;
            }
            entries.add(entry);
        }
        mEntries = Collections.unmodifiableList(entries);
        // A background check that was waiting when this process ended: the
        // process did not survive the time in another app.
        JSONObject background = mStore.object(Store.BACKGROUND);
        if (background != null && background.optInt("pid") != Process.myPid()) {
            mStore.putObject(Store.BACKGROUND, null);
            record(BackgroundCheck.ID, BackgroundCheck.leftover(context, background));
        }
    }

    public Context context() {
        return mContext;
    }

    public Store store() {
        return mStore;
    }

    public List<Entry> entries() {
        return mEntries;
    }

    public Entry entry(String id) {
        for (Entry entry : mEntries) if (entry.check.id().equals(id)) return entry;
        throw new IllegalArgumentException(id);
    }

    // The run.

    public boolean isRunning() {
        return mRunner != null;
    }

    /** The runner's position for the banner: {index, count}, or null when idle. */
    public int[] position() {
        Runner runner = mRunner;
        return runner == null ? null : new int[] {runner.index(), runner.size()};
    }

    public Entry current() {
        Runner runner = mRunner;
        return runner == null ? null : runner.current();
    }

    public void runAll() {
        start(mEntries, Runner.Mode.PERSON);
    }

    public void run(Entry entry) {
        start(Collections.singletonList(entry), Runner.Mode.PERSON);
    }

    // The guided run (Guide).

    /** Starts the guided run, or goes on from its first step without a result of this run. */
    public void runGuided() {
        if (mRunner != null) return;
        if (Guide.startedAt(mStore) == 0) Guide.begin(mStore);
        List<Entry> queue = guidedLeft();
        if (queue.isEmpty()) return;
        start(queue, Runner.Mode.PERSON);
    }

    /** Begins the guided run again from its first step. */
    public void restartGuided() {
        if (mRunner != null) return;
        Guide.begin(mStore);
        changed();
    }

    /** The guided run's steps without a result of this run, in order. */
    public List<Entry> guidedLeft() {
        List<Entry> left = new ArrayList<>();
        for (String id : Guide.steps()) {
            Entry entry = entry(id);
            if (!Guide.done(mStore, entry.result)) left.add(entry);
        }
        return left;
    }

    /** {done, total} of the guided run; done is 0 before it began. */
    public int[] guidedProgress() {
        int total = Guide.steps().size();
        return new int[] {Guide.startedAt(mStore) == 0 ? 0 : total - guidedLeft().size(), total};
    }

    /** The guided run's results as text for the developer. */
    public String guidedText() {
        Map<String, Result> results = new HashMap<>();
        Map<String, String> titles = new HashMap<>();
        Context english = ReportBuilder.english(mContext);
        for (String id : Guide.steps()) {
            Entry entry = entry(id);
            results.put(id, entry.result);
            titles.put(id, english.getString(entry.check.title()));
        }
        return Guide.text(mContext, mStore, results, titles);
    }

    /**
     * A run from adb (Automation): the checks the spec names, optionally after
     * clearing every result. A driven run's prompts wait for adb's answers.
     */
    public void automate(String spec, boolean clear, boolean driven) {
        if (mRunner != null) {
            android.util.Log.e(Automation.TAG, "ERROR a run is in progress; ignored run=" + spec);
            return;
        }
        if (clear) clearResults();
        start(Automation.resolve(mEntries, spec), driven ? Runner.Mode.DRIVEN : Runner.Mode.AUTOMATED);
    }

    private void start(List<Entry> queue, Runner.Mode mode) {
        if (mRunner != null) return;
        mLongestPauseMs = 0;
        mHeartbeat = new Heartbeat();
        mHeartbeat.start();
        mRunner = new Runner(this, queue, mode);
        mRunner.start();
        changed();
    }

    public void stop() {
        if (mRunner != null) mRunner.cancel();
    }

    void runFinished(Runner runner) {
        if (mRunner != runner) return;
        mRunner = null;
        if (mHeartbeat != null) mHeartbeat.finish();
        mHeartbeat = null;
        endCheck();
        changed();
        if (runner.automated()) Automation.done(mContext, mEntries, runner.results(), runner.wasCancelled());
    }

    /** Clears what the last check left on screen and every request still open. */
    void endCheck() {
        mPrompt = null;
        mPromptEntry = null;
        if (mScreen != null) {
            mScreen.hidePrompt();
            mScreen.hideStage();
        }
        mStage = null;
        for (int i = 0; i < mRequests.size(); i++) mRequests.valueAt(i).completeExceptionally(new CancellationException());
        mRequests.clear();
    }

    void setStatus(Entry entry, Status status) {
        entry.status = status;
        changed();
    }

    void setProgress(Entry entry, CharSequence text) {
        entry.progress = text;
        changed();
    }

    /** Records a check's result, shown and saved; any thread. */
    public void record(final String id, final Result result) {
        mStore.saveResult(id, result);
        post(new Runnable() {
            @Override
            public void run() {
                Entry entry = entry(id);
                entry.result = result;
                entry.status = result.status;
                entry.progress = null;
                changed();
            }
        });
    }

    public void clearResults() {
        if (mRunner != null) return;
        mStore.clear();
        for (Entry entry : mEntries) {
            entry.result = null;
            entry.status = Status.NOT_RUN;
            entry.progress = null;
        }
        changed();
    }

    // Listeners and the screen.

    public void addListener(Listener listener) {
        mListeners.add(listener);
    }

    public void removeListener(Listener listener) {
        mListeners.remove(listener);
    }

    void changed() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post(new Runnable() {
                @Override
                public void run() {
                    changed();
                }
            });
            return;
        }
        if (mChangePosted) return;
        mChangePosted = true;
        mMain.post(new Runnable() {
            @Override
            public void run() {
                mChangePosted = false;
                for (Listener listener : new ArrayList<>(mListeners)) listener.onSessionChanged();
            }
        });
    }

    void post(Runnable task) {
        mMain.post(task);
    }

    public void attach(Screen screen) {
        mScreen = screen;
        if (mStage != null) screen.showStage(mStage);
        if (mPrompt != null) screen.showPrompt(mPrompt);
    }

    public void detach(Screen screen) {
        if (mScreen == screen) mScreen = null;
    }

    Activity activity() {
        return mScreen == null ? null : mScreen.activity();
    }

    void showStage(View view) {
        mStage = view;
        if (mScreen != null) mScreen.showStage(view);
    }

    void hideStage() {
        mStage = null;
        if (mScreen != null) mScreen.hideStage();
    }

    // Prompts.

    void showPrompt(PromptHandle handle, Entry entry) {
        if (handle.answer() != null) return;
        mPrompt = handle;
        mPromptEntry = entry;
        if (mScreen != null) mScreen.showPrompt(handle);
        if (entry != null) setStatus(entry, Status.WAITING);
    }

    void promptChanged(PromptHandle handle) {
        if (mPrompt == handle && mScreen != null) mScreen.showPrompt(handle);
    }

    void promptDone(PromptHandle handle) {
        if (mPrompt != handle) return;
        Entry entry = mPromptEntry;
        mPrompt = null;
        mPromptEntry = null;
        if (mScreen != null) mScreen.hidePrompt();
        if (entry != null && entry.status == Status.WAITING) setStatus(entry, Status.RUNNING);
    }

    /** Whether a prompt is open. */
    public boolean asking() {
        return mPrompt != null;
    }

    /** A prompt button was tapped, or adb answered for it. */
    public void answer(Answer answer) {
        if (mPrompt != null) mPrompt.complete(answer);
    }

    // Requests to the system: permissions and activity results.

    int register(CompletableFuture<ActivityResult> future) {
        int code = 0x4000 + (mNextRequest++ & 0x3fff);
        mRequests.put(code, future);
        return code;
    }

    void unregister(int code) {
        mRequests.remove(code);
    }

    public void onActivityResult(int code, int resultCode, Intent data) {
        CompletableFuture<ActivityResult> future = mRequests.get(code);
        if (future == null) return;
        mRequests.remove(code);
        future.complete(new ActivityResult(resultCode, data));
    }

    public void onPermissionsResult(int code) {
        onActivityResult(code, Activity.RESULT_OK, null);
    }

    // The person leaving and coming back.

    public void onScreenStarted() {
        if (mScreenStopped) mReturns.incrementAndGet();
        mScreenStopped = false;
    }

    public void onScreenStopped() {
        mScreenStopped = true;
    }

    /** Any thread. */
    long returns() {
        return mReturns.get();
    }

    long longestPauseMs() {
        return mLongestPauseMs;
    }

    // Events that arrive from outside a check.

    public void onNotificationTap(String token) {
        mNotificationTap = token;
    }

    /** The token of the last DeviceChecker notification the person tapped; any thread. */
    public String notificationTap() {
        return mNotificationTap;
    }

    /**
     * A share arrived at ShareReceiverActivity. It counts for the share check
     * whether or not that check is running: a running check sees the record,
     * otherwise the check's result is updated here.
     */
    public void onShareReceived(JSONObject receipt) {
        mStore.addRecord(Store.SHARES, receipt, 20);
        Entry entry = entry(ShareInCheck.ID);
        if (current() != entry) record(ShareInCheck.ID, ShareInCheck.fromReceipts(mStore.records(Store.SHARES)));
        changed();
    }

    /**
     * Ticks twice a second while a run is in progress. iOS suspends the whole
     * guest while iDroid Emu is in the background, which Android itself never
     * sees; the clocks jumping between two ticks shows it.
     */
    private final class Heartbeat extends Thread {
        private volatile boolean mFinished;

        Heartbeat() {
            super("DeviceChecker heartbeat");
            setDaemon(true);
        }

        void finish() {
            mFinished = true;
            interrupt();
        }

        @Override
        public void run() {
            long lastElapsed = SystemClock.elapsedRealtime();
            long lastWall = System.currentTimeMillis();
            while (!mFinished) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
                long elapsed = SystemClock.elapsedRealtime();
                long wall = System.currentTimeMillis();
                long gap = Math.max(elapsed - lastElapsed, wall - lastWall) - 500;
                if (gap > 2500) {
                    mLongestPauseMs = Math.max(mLongestPauseMs, gap);
                    mReturns.incrementAndGet();
                }
                lastElapsed = elapsed;
                lastWall = wall;
            }
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

import android.app.ActivityManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.util.Shell;

/**
 * Runs su in a process of its own (":su"). KernelSU decides what a process
 * may do when Android starts it, so a grant the person gives in the manager
 * reaches only processes started afterwards: the check ends this process
 * before it asks again, and the next call starts it anew.
 */
public final class RootProbe extends ContentProvider {
    private static final String AUTHORITY = "app.iemu.idroid.devicechecker.rootprobe";
    private static final String PROCESS_SUFFIX = ":su";
    /** The exit status of an su that never answered: no process exits with it. */
    public static final int NO_ANSWER = -2;

    /**
     * su -c id in a process started now: its exit status (NO_ANSWER when the
     * process never answered), output and whether it ran out of time.
     */
    public static Shell.Outcome su(Context context) throws InterruptedException {
        stop(context);
        Bundle answer = null;
        for (int attempt = 0; attempt < 3 && answer == null; attempt++) {
            try {
                answer = context.getContentResolver().call(Uri.parse("content://" + AUTHORITY), "su", null, null);
            } catch (RuntimeException e) {
                // The ended process was still on its way out; Android starts a new one next time.
                Thread.sleep(500);
            }
        }
        if (answer == null) return Shell.outcome(NO_ANSWER, "the su process did not answer", false);
        return Shell.outcome(answer.getInt("exit"), answer.getString("output", ""), answer.getBoolean("timed_out"));
    }

    /** Ends the ":su" process if it runs, and waits up to two seconds for it to go. */
    private static void stop(Context context) throws InterruptedException {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        String name = context.getPackageName() + PROCESS_SUFFIX;
        long deadline = SystemClock.elapsedRealtime() + 2000;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean running = false;
            java.util.List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
            if (processes != null) {
                for (ActivityManager.RunningAppProcessInfo process : processes) {
                    if (name.equals(process.processName)) {
                        running = true;
                        Process.killProcess(process.pid);
                    }
                }
            }
            if (!running) return;
            Thread.sleep(100);
        }
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle answer = new Bundle();
        if (!"su".equals(method)) return answer;
        try {
            Shell.Outcome outcome = Shell.command(15_000, "su", "-c", "id");
            answer.putInt("exit", outcome.exit);
            answer.putString("output", outcome.output);
            answer.putBoolean("timed_out", outcome.timedOut);
        } catch (InterruptedException e) {
            answer.putInt("exit", NO_ANSWER);
            answer.putString("output", "interrupted");
        }
        return answer;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}

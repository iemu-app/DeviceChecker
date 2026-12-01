// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import android.content.Intent;
import android.view.View;

import java.util.List;

/**
 * What a running check may ask of DeviceChecker's screen and of the person.
 * Every method may be called from the check's worker thread; the blocking ones
 * throw InterruptedException when the run is cancelled.
 */
public interface Reporter {
    /** A short line under the check's row and in the banner, in the person's language. */
    void progress(CharSequence text);

    /** Shows a prompt and waits for its answer. */
    Answer ask(Prompt prompt) throws InterruptedException;

    /** Shows a prompt without waiting: the check can update and complete it itself. */
    PromptHandle show(Prompt prompt);

    /** Asks a Yes or No question in a dialog over everything else on the screen. */
    Answer askInDialog(CharSequence question) throws Exception;

    /** Runs a task on the main thread with the screen's activity and returns its result. */
    <T> T onScreen(ScreenTask<T> task) throws Exception;

    /**
     * Runs a task on the main thread with the screen's activity without
     * waiting, and ignores its failure: for clean-up in a finally block,
     * which must also work after the run was cancelled.
     */
    void post(ScreenTask<?> task);

    /**
     * Shows the view the factory makes over the check list until the check
     * ends or calls hideStage. The prompt stays below it, never on top.
     */
    <V extends View> V showStage(ScreenTask<V> factory) throws Exception;

    void hideStage();

    /** Asks for runtime permissions; returns the ones still denied. */
    List<String> request(String... permissions) throws Exception;

    ActivityResult startForResult(Intent intent) throws Exception;

    void startActivity(Intent intent) throws Exception;

    /** Sleeps, and throws InterruptedException as soon as the run is cancelled. */
    void sleep(long ms) throws InterruptedException;

    /**
     * Counts the person coming back to DeviceChecker: Android stopping and
     * restarting the activity, or the guest resuming after iOS suspended it
     * (seen as a jump in the clocks). Checks compare it before and after.
     */
    long returns();

    /** The longest time the guest stood still during this run, in milliseconds. */
    long longestPauseMs();
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import android.os.SystemClock;

/**
 * A prompt on screen. A button completes it; so can the check, when what it
 * waits for happens. The live line under the prompt shows readings as they
 * change.
 */
public final class PromptHandle {
    /** Told about changes, on any thread; the session moves them to the main thread. */
    public interface Callback {
        void changed(PromptHandle handle);

        void done(PromptHandle handle);
    }

    public final Prompt prompt;
    private final Callback mCallback;
    private Answer mAnswer;
    private CharSequence mLive;

    public PromptHandle(Prompt prompt, Callback callback) {
        this.prompt = prompt;
        mCallback = callback;
    }

    public synchronized CharSequence live() {
        return mLive;
    }

    public void setLive(CharSequence text) {
        synchronized (this) {
            if (mAnswer != null) return;
            mLive = text;
        }
        mCallback.changed(this);
    }

    /** Ends the prompt with an answer; only the first answer counts. */
    public boolean complete(Answer answer) {
        synchronized (this) {
            if (mAnswer != null) return false;
            mAnswer = answer;
            notifyAll();
        }
        mCallback.done(this);
        return true;
    }

    public synchronized Answer answer() {
        return mAnswer;
    }

    public Answer await() throws InterruptedException {
        synchronized (this) {
            while (mAnswer == null) wait();
            return mAnswer;
        }
    }

    /** Waits at most ms milliseconds; null when the prompt is still open. */
    public Answer await(long ms) throws InterruptedException {
        long end = SystemClock.uptimeMillis() + ms;
        synchronized (this) {
            while (mAnswer == null) {
                long left = end - SystemClock.uptimeMillis();
                if (left <= 0) return null;
                wait(left);
            }
            return mAnswer;
        }
    }
}

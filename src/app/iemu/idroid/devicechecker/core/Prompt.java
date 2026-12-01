// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import android.graphics.Bitmap;

import app.iemu.idroid.devicechecker.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A question or an instruction for the person, shown in a panel below the
 * check list (never over a check's own view, which may be a region the host
 * fills). Each button is a string resource, 0 when it is not shown.
 */
public final class Prompt {
    public final CharSequence text;
    public final CharSequence hint;
    public final List<Bitmap> images;
    public final int yes;
    public final int no;
    public final int again;
    public final int skip;

    private Prompt(Builder b) {
        text = b.mText;
        hint = b.mHint;
        images = Collections.unmodifiableList(new ArrayList<>(b.mImages));
        yes = b.mYes;
        no = b.mNo;
        again = b.mAgain;
        skip = b.mSkip;
    }

    /** A question the person judges: Yes, No and Skip. */
    public static Builder question(CharSequence text) {
        return new Builder(text).yes(R.string.answer_yes).no(R.string.answer_no).skip(R.string.answer_skip);
    }

    /** Something the person does, then confirms with the action button, or skips. */
    public static Builder action(CharSequence text, int actionLabel) {
        return new Builder(text).yes(actionLabel).skip(R.string.answer_skip);
    }

    /** An instruction the check completes itself when it sees the result; Skip only. */
    public static Builder waiting(CharSequence text) {
        return new Builder(text).skip(R.string.answer_skip);
    }

    public static final class Builder {
        private final CharSequence mText;
        private CharSequence mHint;
        private final List<Bitmap> mImages = new ArrayList<>();
        private int mYes;
        private int mNo;
        private int mAgain;
        private int mSkip;

        private Builder(CharSequence text) {
            mText = text;
        }

        public Builder hint(CharSequence hint) {
            mHint = hint;
            return this;
        }

        public Builder image(Bitmap image) {
            if (image != null) mImages.add(image);
            return this;
        }

        public Builder yes(int label) {
            mYes = label;
            return this;
        }

        public Builder no(int label) {
            mNo = label;
            return this;
        }

        public Builder again(int label) {
            mAgain = label;
            return this;
        }

        public Builder skip(int label) {
            mSkip = label;
            return this;
        }

        public Prompt build() {
            return new Prompt(this);
        }
    }
}

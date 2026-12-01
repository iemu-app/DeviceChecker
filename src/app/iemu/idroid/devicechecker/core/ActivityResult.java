// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import android.content.Intent;

/** What an activity a check started for a result gave back. */
public final class ActivityResult {
    public final int resultCode;
    public final Intent data;

    public ActivityResult(int resultCode, Intent data) {
        this.resultCode = resultCode;
        this.data = data;
    }
}

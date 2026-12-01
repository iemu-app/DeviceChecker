// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.os.Build;
import android.view.Window;

/** Window setup shared by the activities. */
public final class Screens {
    private Screens() {
    }

    /**
     * Draws the window edge to edge. Android 15 and later do it for an app
     * that targets them; earlier versions need the call, so the activities
     * have one insets path on every version.
     */
    public static void edgeToEdge(Window window) {
        if (Build.VERSION.SDK_INT < 35) legacyEdgeToEdge(window);
    }

    @SuppressWarnings("deprecation")
    private static void legacyEdgeToEdge(Window window) {
        window.setDecorFitsSystemWindows(false);
    }
}

// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import android.app.Activity;

/** Work a check runs on the main thread with DeviceChecker's screen. */
public interface ScreenTask<T> {
    T run(Activity activity) throws Exception;
}

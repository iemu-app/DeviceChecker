// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

/** How a prompt ended: one of its buttons, or the check itself saw what it waited for. */
public enum Answer {
    YES,
    NO,
    AGAIN,
    SKIP,
    /** The check completed the prompt: the event it was waiting for happened. */
    EVENT
}

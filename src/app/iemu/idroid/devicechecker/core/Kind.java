// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

/** How much of a check needs the person. */
public enum Kind {
    /** Measures on its own: no prompt, nothing for the person to do. Automation's "auto" runs these. */
    AUTOMATIC,
    /** The person does something (turns the device, speaks, takes a photo) and the check judges the result. */
    INTERACTIVE,
    /** The person judges the result: a question with Yes and No. */
    MANUAL
}

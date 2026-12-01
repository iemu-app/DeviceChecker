// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

/** Where a check stands: its state on screen while it runs, then its verdict. */
public enum Status {
    NOT_RUN("not run"),
    RUNNING("running"),
    WAITING("needs answer"),
    PASS("PASS"),
    WARN("WARN"),
    FAIL("FAIL"),
    SKIP("SKIP"),
    INFO("INFO");

    /** The word the report uses. The report stays English for the developer. */
    public final String report;

    Status(String report) {
        this.report = report;
    }

    /** WARN and FAIL are what the report's Problems section lists. */
    public boolean isProblem() {
        return this == FAIL || this == WARN;
    }
}

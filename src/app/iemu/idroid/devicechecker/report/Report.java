// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.report;

/** A finished report: the same data as Markdown and as JSON, and what an issue starts with. */
public final class Report {
    /** "report-YYYYMMDD-HHMMSS", the files' name without extension. */
    public final String name;
    public final String markdown;
    public final String json;
    public final String issueTitle;
    public final String issueBody;

    Report(String name, String markdown, String json, String issueTitle, String issueBody) {
        this.name = name;
        this.markdown = markdown;
        this.json = json;
        this.issueTitle = issueTitle;
        this.issueBody = issueBody;
    }
}

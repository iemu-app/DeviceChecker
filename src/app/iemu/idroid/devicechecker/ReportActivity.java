// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import app.iemu.idroid.devicechecker.report.Report;
import app.iemu.idroid.devicechecker.report.ReportBuilder;
import app.iemu.idroid.devicechecker.report.ReportFiles;
import app.iemu.idroid.devicechecker.util.Screens;

/**
 * The report: built from the last results, saved to Download/DeviceChecker
 * as Markdown and JSON, then shared, copied or opened as a new issue.
 */
public final class ReportActivity extends Activity {
    /** Binder transactions are limited to about 1 MB; a larger report goes as the file only. */
    private static final int MAX_EXTRA_TEXT = 200_000;

    private TextView mStatus;
    private TextView mText;
    private Button mShare;
    private Button mCopy;
    private Button mIssue;
    private Report mReport;
    private ReportFiles.Saved mSaved;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Screens.edgeToEdge(getWindow());
        setContentView(R.layout.activity_report);
        findViewById(R.id.root).setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            }
        });
        mStatus = findViewById(R.id.report_status);
        mText = findViewById(R.id.report_text);
        mShare = findViewById(R.id.share);
        mCopy = findViewById(R.id.copy);
        mIssue = findViewById(R.id.issue);
        // The Issue button exists only once the build names an issue tracker.
        mIssue.setVisibility(getString(R.string.issue_url).isEmpty() ? View.GONE : View.VISIBLE);
        setEnabled(false);
        mStatus.setText(R.string.report_saving);
        mShare.setOnClickListener(v -> share());
        mCopy.setOnClickListener(v -> copy(true));
        mIssue.setOnClickListener(v -> openIssue());

        final Session session = Session.get(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                Report report = null;
                ReportFiles.Saved saved = null;
                String error = null;
                try {
                    report = ReportBuilder.build(ReportActivity.this, session.entries());
                    saved = ReportFiles.save(ReportActivity.this, report);
                } catch (Exception e) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                final Report built = report;
                final ReportFiles.Saved files = saved;
                final String failure = error;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        shown(built, files, failure);
                    }
                });
            }
        }, "DeviceChecker report").start();
    }

    private void shown(Report report, ReportFiles.Saved saved, String error) {
        if (isDestroyed()) return;
        mReport = report;
        mSaved = saved;
        if (report != null) mText.setText(report.markdown);
        if (saved != null) {
            mStatus.setText(getString(R.string.report_saved, saved.markdownName, saved.jsonName));
        } else {
            mStatus.setText(getString(R.string.report_not_saved, String.valueOf(error)));
        }
        setEnabled(report != null);
    }

    private void setEnabled(boolean enabled) {
        mShare.setEnabled(enabled);
        mCopy.setEnabled(enabled);
        mIssue.setEnabled(enabled);
    }

    /** The .md file as a content URI, and the text itself for targets that take only text. */
    private void share() {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.putExtra(Intent.EXTRA_SUBJECT, mReport.issueTitle);
        if (mReport.markdown.length() <= MAX_EXTRA_TEXT) send.putExtra(Intent.EXTRA_TEXT, mReport.markdown);
        else send.putExtra(Intent.EXTRA_TEXT, mReport.issueBody);
        if (mSaved != null) {
            send.setType("text/markdown");
            send.putExtra(Intent.EXTRA_STREAM, mSaved.markdown);
            send.setClipData(ClipData.newRawUri(mSaved.markdownName, mSaved.markdown));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            send.setType("text/plain");
        }
        startActivity(Intent.createChooser(send, getString(R.string.share_chooser)));
    }

    private void copy(boolean confirm) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText(mReport.name, mReport.markdown));
        // Android 13 and later confirm a copy themselves.
        if (confirm && Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    /** A new issue with a short summary; the full report goes on the clipboard to paste. */
    private void openIssue() {
        copy(false);
        Uri uri = Uri.parse(getString(R.string.issue_url)).buildUpon()
                .appendQueryParameter("title", mReport.issueTitle)
                .appendQueryParameter("body", mReport.issueBody)
                .build();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
            Toast.makeText(this, R.string.issue_copied, Toast.LENGTH_LONG).show();
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show();
        }
    }
}

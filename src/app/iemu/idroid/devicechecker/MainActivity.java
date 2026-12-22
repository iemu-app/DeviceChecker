// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Status;
import app.iemu.idroid.devicechecker.report.ReportBuilder;
import app.iemu.idroid.devicechecker.util.Screens;

/**
 * The check list, the Run all / Report buttons, and the screen a running
 * check uses: its stage (a view over the list) and its prompt (a panel at the
 * bottom, so it never covers the stage).
 */
public final class MainActivity extends Activity implements Session.Screen, Session.Listener {
    public static final String ACTION_NOTIFICATION_TAP = "app.iemu.idroid.devicechecker.NOTIFICATION_TAP";
    public static final String EXTRA_TOKEN = "token";

    /** Configuration changes that need fresh resources, applied once no check runs. */
    private static final int RECREATE_CHANGES = ActivityInfo.CONFIG_UI_MODE | ActivityInfo.CONFIG_LOCALE
            | ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_DENSITY | ActivityInfo.CONFIG_LAYOUT_DIRECTION;

    private Session mSession;
    private CheckAdapter mAdapter;
    private TextView mBanner;
    private Button mRunAll;
    private Button mReport;
    private Button mClear;
    private Button mGuided;
    private Button mGuidedCopy;
    private Button mGuidedRestart;
    private ViewGroup mStage;
    private View mPromptPanel;
    private TextView mPromptText;
    private TextView mPromptHint;
    private TextView mPromptLive;
    private LinearLayout mPromptImages;
    private Button mYes;
    private Button mNo;
    private Button mAgain;
    private Button mSkip;
    private PromptHandle mShownPrompt;
    private Configuration mConfiguration;
    private boolean mRecreatePending;
    private OnBackInvokedCallback mBackCallback;
    private boolean mBackRegistered;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        mSession = Session.get(this);
        mConfiguration = new Configuration(getResources().getConfiguration());
        Screens.edgeToEdge(getWindow());
        setContentView(R.layout.activity_main);
        View root = findViewById(R.id.root);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                // The prompt panel sits at the bottom: with the keyboard up it
                // moves above the keyboard instead of under it.
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                return WindowInsets.CONSUMED;
            }
        });

        mBanner = findViewById(R.id.banner);
        mRunAll = findViewById(R.id.run_all);
        mReport = findViewById(R.id.report);
        mClear = findViewById(R.id.clear);
        mGuided = findViewById(R.id.guided);
        mGuidedCopy = findViewById(R.id.guided_copy);
        mGuidedRestart = findViewById(R.id.guided_restart);
        mStage = findViewById(R.id.stage);
        mPromptPanel = findViewById(R.id.prompt);
        mPromptText = findViewById(R.id.prompt_text);
        mPromptHint = findViewById(R.id.prompt_hint);
        mPromptLive = findViewById(R.id.prompt_live);
        mPromptImages = findViewById(R.id.prompt_images);
        mYes = findViewById(R.id.prompt_yes);
        mNo = findViewById(R.id.prompt_no);
        mAgain = findViewById(R.id.prompt_again);
        mSkip = findViewById(R.id.prompt_skip);
        answerOn(mYes, Answer.YES);
        answerOn(mNo, Answer.NO);
        answerOn(mAgain, Answer.AGAIN);
        answerOn(mSkip, Answer.SKIP);

        ListView list = findViewById(R.id.list);
        mAdapter = new CheckAdapter(this, mSession.entries());
        list.setAdapter(mAdapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Session.Entry entry = mAdapter.entryAt(position);
                if (entry == null) return;
                if (mSession.isRunning()) {
                    Toast.makeText(MainActivity.this, R.string.busy, Toast.LENGTH_SHORT).show();
                } else {
                    mSession.run(entry);
                }
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                Session.Entry entry = mAdapter.entryAt(position);
                if (entry == null) return false;
                showDetails(entry);
                return true;
            }
        });

        mRunAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mSession.isRunning()) mSession.stop();
                else mSession.runAll();
            }
        });
        mReport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ReportActivity.class));
            }
        });
        mClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this).setMessage(R.string.clear_confirm)
                        .setPositiveButton(R.string.clear, (d, w) -> mSession.clearResults())
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        });

        mGuided.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSession.runGuided();
            }
        });
        mGuidedCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.guide_copy_label), mSession.guidedText()));
                Toast.makeText(MainActivity.this, R.string.guide_copied, Toast.LENGTH_SHORT).show();
            }
        });
        mGuidedRestart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this).setMessage(R.string.guide_restart_confirm)
                        .setPositiveButton(R.string.guide_restart, (d, w) -> mSession.restartGuided())
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        });

        if (Build.VERSION.SDK_INT >= 33) {
            mBackCallback = new OnBackInvokedCallback() {
                @Override
                public void onBackInvoked() {
                    mSession.stop();
                }
            };
        }
        mSession.addListener(this);
        mSession.attach(this);
        // A recreated activity has the same intent: an automated run starts only once.
        if (state == null) handleIntent(getIntent());
        onSessionChanged();
    }

    private void answerOn(Button button, final Answer answer) {
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mSession.answer(answer);
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** The notification check's notification tapped on the device, or an automated run from adb. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (ACTION_NOTIFICATION_TAP.equals(intent.getAction())) {
            mSession.onNotificationTap(intent.getStringExtra(EXTRA_TOKEN));
        }
        String run = intent.getStringExtra(Automation.EXTRA_RUN);
        if (run != null) {
            boolean clear = intent.getBooleanExtra(Automation.EXTRA_CLEAR, false);
            intent.removeExtra(Automation.EXTRA_RUN);
            boolean driven = intent.getBooleanExtra(Automation.EXTRA_DRIVEN, false);
            intent.removeExtra(Automation.EXTRA_CLEAR);
            intent.removeExtra(Automation.EXTRA_DRIVEN);
            mSession.automate(run, clear, driven);
        }
        String answer = intent.getStringExtra(Automation.EXTRA_ANSWER);
        if (answer != null) {
            intent.removeExtra(Automation.EXTRA_ANSWER);
            Automation.answer(mSession, answer);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        mSession.onScreenStarted();
    }

    @Override
    protected void onStop() {
        mSession.onScreenStopped();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mSession.removeListener(this);
        mSession.detach(this);
        if (isFinishing()) mSession.stop();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        int changes = mConfiguration.diff(configuration);
        mConfiguration = new Configuration(configuration);
        if ((changes & RECREATE_CHANGES) == 0) return;
        if (mSession.isRunning()) mRecreatePending = true;
        else recreate();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        mSession.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        mSession.onPermissionsResult(requestCode);
    }

    /** Back stops a running check; on Android 13 and later the callback below does it. */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (mSession.isRunning()) mSession.stop();
        else super.onBackPressed();
    }

    // Session.Listener

    @Override
    public void onSessionChanged() {
        boolean running = mSession.isRunning();
        mAdapter.notifyDataSetChanged();
        mRunAll.setText(running ? R.string.stop : R.string.run_all);
        // A run keeps the display on, and iDroid the device with it: a device
        // that locks itself ends a run nobody touches.
        mRunAll.setKeepScreenOn(running);
        mReport.setEnabled(!running);
        mClear.setEnabled(!running);
        int[] guided = mSession.guidedProgress();
        mGuided.setEnabled(!running && guided[0] < guided[1]);
        mGuided.setText(guided[0] == 0 ? R.string.guide_start : R.string.guide_continue);
        mGuidedCopy.setEnabled(!running && guided[0] > 0);
        mGuidedRestart.setEnabled(!running && guided[0] > 0);
        mBanner.setText(banner(running));
        if (mBackCallback != null && running != mBackRegistered) {
            OnBackInvokedDispatcher dispatcher = getOnBackInvokedDispatcher();
            if (running) dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, mBackCallback);
            else dispatcher.unregisterOnBackInvokedCallback(mBackCallback);
            mBackRegistered = running;
        }
        if (!running && mRecreatePending) {
            mRecreatePending = false;
            recreate();
        }
    }

    private CharSequence banner(boolean running) {
        int[] position = mSession.position();
        Session.Entry current = mSession.current();
        if (running && position != null && current != null) {
            String text = getString(R.string.banner_running, position[0] + 1, position[1], getString(current.check.title()));
            return current.progress == null ? text : text + "\n" + current.progress;
        }
        int[] counts = ReportBuilder.counts(mSession.entries());
        int[] guided = mSession.guidedProgress();
        String guide = guided[0] == 0 ? getString(R.string.guide_banner_new)
                : guided[0] < guided[1] ? getString(R.string.guide_banner_progress, guided[0], guided[1])
                : getString(R.string.guide_banner_done, guided[1]);
        return guide + "\n" + getString(R.string.banner_idle) + "\n" + getString(R.string.banner_counts,
                counts[0], counts[1], counts[2], counts[3], counts[4]);
    }

    private void showDetails(Session.Entry entry) {
        new AlertDialog.Builder(this)
                .setTitle(entry.check.title())
                .setMessage(ReportBuilder.details(this, entry))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    // Session.Screen

    @Override
    public Activity activity() {
        return this;
    }

    @Override
    public void showPrompt(PromptHandle handle) {
        Prompt prompt = handle.prompt;
        if (mShownPrompt != handle) {
            mShownPrompt = handle;
            mPromptText.setText(prompt.text);
            mPromptHint.setText(prompt.hint);
            mPromptHint.setVisibility(prompt.hint == null ? View.GONE : View.VISIBLE);
            mPromptImages.removeAllViews();
            int height = getResources().getDimensionPixelSize(R.dimen.prompt_image_height);
            for (Bitmap image : prompt.images) {
                ImageView view = new ImageView(this);
                view.setImageBitmap(image);
                view.setAdjustViewBounds(true);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, height);
                params.setMarginEnd(getResources().getDimensionPixelSize(R.dimen.gap));
                mPromptImages.addView(view, params);
            }
            mPromptImages.setVisibility(prompt.images.isEmpty() ? View.GONE : View.VISIBLE);
            label(mYes, prompt.yes);
            label(mNo, prompt.no);
            label(mAgain, prompt.again);
            label(mSkip, prompt.skip);
        }
        CharSequence live = handle.live();
        mPromptLive.setText(live);
        mPromptLive.setVisibility(live == null ? View.GONE : View.VISIBLE);
        mPromptPanel.setVisibility(View.VISIBLE);
    }

    private static void label(Button button, int text) {
        button.setVisibility(text == 0 ? View.GONE : View.VISIBLE);
        if (text != 0) button.setText(text);
    }

    @Override
    public void hidePrompt() {
        mShownPrompt = null;
        mPromptPanel.setVisibility(View.GONE);
        mPromptImages.removeAllViews();
    }

    @Override
    public void showStage(View view) {
        mStage.removeAllViews();
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        mStage.addView(view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mStage.setVisibility(View.VISIBLE);
    }

    @Override
    public void hideStage() {
        mStage.removeAllViews();
        mStage.setVisibility(View.GONE);
    }

    /** The localized word for a status, for the list. */
    static int statusLabel(Status status) {
        switch (status) {
            case RUNNING: return R.string.status_running;
            case WAITING: return R.string.status_waiting;
            case PASS: return R.string.status_pass;
            case WARN: return R.string.status_warn;
            case FAIL: return R.string.status_fail;
            case SKIP: return R.string.status_skip;
            case INFO: return R.string.status_info;
            default: return R.string.status_not_run;
        }
    }
}

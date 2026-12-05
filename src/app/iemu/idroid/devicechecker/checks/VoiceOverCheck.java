// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * iOS's VoiceOver reads and drives Android: there is no TalkBack, and
 * iDroid's accessibility bridge (IDroidHost's AccessibilityBridge, enabled
 * while VoiceOver, Switch Control or Voice Control runs) gives the device
 * Android's accessibility tree. The person turns VoiceOver on and
 * double-taps a button, which must arrive as the accessibility click action,
 * not as a touch; the person then says whether VoiceOver read its label.
 */
public final class VoiceOverCheck extends Check {
    private static final String BRIDGE_PACKAGE = "app.iemu.idroid.host";
    private static final String BRIDGE_CLASS = ".AccessibilityBridge";
    private static final long WAIT_MS = 180_000;

    public VoiceOverCheck() {
        super("voiceover", Section.IOS, R.string.check_voiceover, R.string.check_voiceover_desc, Kind.INTERACTIVE);
    }

    /** What reached the button: written on the main thread, read on the check's. */
    private static final class Events {
        /** Inside the accessibility click action, so the click listener knows the click is not a touch. */
        boolean inAction;
        volatile int clicks;
        volatile int touches;
        volatile int focus;
        volatile long clickedAt;
        volatile PromptHandle prompt;
        final List<String> actions = new ArrayList<>();

        synchronized void action(String name) {
            if (actions.size() < 20) actions.add(name);
        }

        synchronized String actions() {
            return actions.isEmpty() ? "none" : String.join(", ", actions);
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        AccessibilityManager manager = context.getSystemService(AccessibilityManager.class);
        b.metric("accessibility_on_at_start", manager.isEnabled())
                .metric("touch_exploration_at_start", manager.isTouchExplorationEnabled())
                .metric("services_at_start", services(manager))
                .metric("bridge_installed", installed(manager));

        final Events events = new Events();
        reporter.showStage(new ScreenTask<View>() {
            @Override
            public View run(Activity activity) {
                int pad = (int) (24 * activity.getResources().getDisplayMetrics().density);
                FrameLayout stage = new FrameLayout(activity);
                stage.setPadding(pad, pad, pad, pad);
                Button button = new Button(activity);
                button.setText(R.string.voiceover_button);
                button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                button.setMinHeight(4 * pad);
                button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override
                    public boolean performAccessibilityAction(View host, int action, Bundle arguments) {
                        if (action == AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) {
                            events.focus++;
                            events.action("accessibility focus");
                        } else if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                            events.action("click");
                            events.inAction = true;
                            try {
                                return super.performAccessibilityAction(host, action, arguments);
                            } finally {
                                events.inAction = false;
                                events.clicks++;
                                if (events.clickedAt == 0) events.clickedAt = SystemClock.elapsedRealtime();
                                PromptHandle prompt = events.prompt;
                                if (prompt != null) prompt.complete(Answer.EVENT);
                            }
                        } else {
                            events.action(name(action));
                        }
                        return super.performAccessibilityAction(host, action, arguments);
                    }
                });
                button.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (events.inAction) return;
                        events.touches++;
                        events.action("touch");
                    }
                });
                stage.addView(button, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
                return stage;
            }
        });

        PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(R.string.voiceover_prompt)).build());
        events.prompt = prompt;
        if (events.clicks > 0) prompt.complete(Answer.EVENT);
        long start = SystemClock.elapsedRealtime();
        boolean bridgeSeen = false;
        boolean exploreSeen = false;
        Answer answer = null;
        try {
            while (SystemClock.elapsedRealtime() - start < WAIT_MS) {
                boolean bridge = bridgeOn(manager);
                bridgeSeen |= bridge;
                exploreSeen |= manager.isTouchExplorationEnabled();
                answer = prompt.await(500);
                if (answer != null) break;
                prompt.setLive(context.getString(R.string.voiceover_live,
                        context.getString(manager.isEnabled() ? R.string.value_on : R.string.value_off),
                        context.getString(bridge ? R.string.value_on : R.string.value_off),
                        context.getString(events.focus > 0 ? R.string.value_yes : R.string.value_no),
                        context.getString(events.touches > 0 ? R.string.value_yes : R.string.value_no)));
            }
        } finally {
            prompt.complete(Answer.EVENT);
        }
        b.metric("bridge_on_during_check", bridgeSeen).metric("touch_exploration_during_check", exploreSeen)
                .metric("accessibility_clicks", events.clicks).metric("touches", events.touches)
                .metric("accessibility_focus", events.focus > 0).metric("actions", events.actions());

        if (events.clicks > 0) {
            b.metric("click_s", Math.max(0, events.clickedAt - start) / 1000);
            Answer read = reporter.ask(Prompt.question(context.getString(R.string.voiceover_question))
                    .hint(context.getString(R.string.voiceover_question_hint)).build());
            b.metric("label_read", read.name().toLowerCase(Locale.ROOT));
            b.key("click arrived · label " + read.name().toLowerCase(Locale.ROOT));
            String focus = events.focus > 0 ? "" : "; the button never got the accessibility focus";
            if (read == Answer.NO) {
                return b.fail("VoiceOver's double tap arrived as an accessibility click, but VoiceOver did not read the button's label");
            }
            if (read != Answer.YES) {
                return b.warn("VoiceOver's double tap arrived as an accessibility click; reading the label was not judged" + focus);
            }
            return b.pass("VoiceOver read the button's label, and its double tap arrived as an accessibility click" + focus);
        }
        b.key((events.touches > 0 ? "touched" : "no click") + " · bridge " + (bridgeSeen ? "on" : "off"));
        if (events.touches > 0) {
            return b.warn("The button was touched directly: VoiceOver was not used, or its double tap arrived as a touch");
        }
        if (answer == Answer.SKIP) return b.skip("Skipped by the person");
        String within = " within " + WAIT_MS / 1000 + " s";
        if (events.focus > 0) {
            return b.fail("VoiceOver focused the button, but its double tap never arrived as a click" + within);
        }
        if (!bridgeSeen) {
            return b.fail("Android's accessibility bridge never came on: VoiceOver did not reach Android" + within);
        }
        return b.fail("The accessibility bridge was on, but nothing reached the button" + within);
    }

    /** The enabled accessibility services, as package/class. */
    private static String services(AccessibilityManager manager) {
        List<String> ids = new ArrayList<>();
        for (AccessibilityServiceInfo info : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            ids.add(info.getId());
        }
        return ids.isEmpty() ? "none" : String.join(", ", ids);
    }

    private static boolean bridgeOn(AccessibilityManager manager) {
        for (AccessibilityServiceInfo info : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (isBridge(info)) return true;
        }
        return false;
    }

    private static boolean installed(AccessibilityManager manager) {
        for (AccessibilityServiceInfo info : manager.getInstalledAccessibilityServiceList()) {
            if (isBridge(info)) return true;
        }
        return false;
    }

    private static boolean isBridge(AccessibilityServiceInfo info) {
        String id = info.getId();
        return id != null && id.startsWith(BRIDGE_PACKAGE + "/") && id.endsWith(BRIDGE_CLASS);
    }

    private static String name(int action) {
        switch (action) {
            case AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS: return "clear accessibility focus";
            case AccessibilityNodeInfo.ACTION_LONG_CLICK: return "long click";
            case AccessibilityNodeInfo.ACTION_FOCUS: return "focus";
            case AccessibilityNodeInfo.ACTION_SELECT: return "select";
            default: return String.format(Locale.ROOT, "action 0x%x", action);
        }
    }
}

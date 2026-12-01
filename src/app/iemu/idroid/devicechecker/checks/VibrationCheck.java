// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;

import java.util.Arrays;

/**
 * Haptics: a vibration pattern through the Vibrator (the iPhone's Taptic
 * Engine plays it), then the four View haptic feedback constants apps use
 * most. iPads have no Taptic Engine, so there the check is skipped.
 */
public final class VibrationCheck extends Check {
    private static final int[] HAPTICS = {HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.LONG_PRESS,
        HapticFeedbackConstants.CONFIRM, HapticFeedbackConstants.REJECT};
    private static final String[] HAPTIC_NAMES = {"VIRTUAL_KEY", "LONG_PRESS", "CONFIRM", "REJECT"};

    public VibrationCheck() {
        super("vibration", Section.AUDIO, R.string.check_vibration, R.string.check_vibration_desc, Kind.MANUAL);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Vibrator vibrator = vibrator(context);
        boolean has = vibrator != null && vibrator.hasVibrator();
        b.metric("has_vibrator", has);
        if (!has) return b.skip("No vibrator (an iPad has no Taptic Engine)");
        b.metric("amplitude_control", vibrator.hasAmplitudeControl());
        b.metric("effects_supported (click, double click, tick, heavy click)", Arrays.toString(vibrator.areEffectsSupported(
                VibrationEffect.EFFECT_CLICK, VibrationEffect.EFFECT_DOUBLE_CLICK, VibrationEffect.EFFECT_TICK,
                VibrationEffect.EFFECT_HEAVY_CLICK)));

        Answer pattern;
        do {
            reporter.progress(context.getString(R.string.vibration_playing));
            vibrator.vibrate(VibrationEffect.createWaveform(new long[] {0, 400}, new int[] {0, 255}, -1));
            reporter.sleep(700);
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            reporter.sleep(300);
            pattern = reporter.ask(Prompt.question(context.getString(R.string.vibration_pattern_question))
                    .again(R.string.answer_again).build());
        } while (pattern == Answer.AGAIN);
        b.metric("pattern_felt", pattern.name().toLowerCase(java.util.Locale.ROOT));

        Answer haptics;
        StringBuilder performed = new StringBuilder();
        do {
            reporter.progress(context.getString(R.string.vibration_playing));
            performed.setLength(0);
            for (int i = 0; i < HAPTICS.length; i++) {
                final int constant = HAPTICS[i];
                boolean done = reporter.onScreen(new ScreenTask<Boolean>() {
                    @Override
                    public Boolean run(Activity activity) {
                        View view = activity.getWindow().getDecorView();
                        return view.performHapticFeedback(constant);
                    }
                });
                performed.append(performed.length() == 0 ? "" : ", ").append(HAPTIC_NAMES[i]).append('=').append(done);
                reporter.sleep(700);
            }
            haptics = reporter.ask(Prompt.question(context.getString(R.string.vibration_haptics_question))
                    .again(R.string.answer_again).build());
        } while (haptics == Answer.AGAIN);
        b.metric("performHapticFeedback", performed.toString());
        b.metric("haptics_felt", haptics.name().toLowerCase(java.util.Locale.ROOT));

        if (pattern == Answer.SKIP && haptics == Answer.SKIP) return b.skip("Skipped by the person");
        if (pattern == Answer.NO || haptics == Answer.NO) {
            return b.fail("Not felt: " + (pattern == Answer.NO ? "the vibration pattern" : "")
                    + (pattern == Answer.NO && haptics == Answer.NO ? " and " : "")
                    + (haptics == Answer.NO ? "the haptic feedback" : ""));
        }
        if (pattern == Answer.SKIP || haptics == Answer.SKIP) {
            return b.pass("Felt " + (pattern == Answer.YES ? "the vibration pattern" : "the haptic feedback")
                    + "; the other part was skipped");
        }
        return b.pass("The person felt the vibration pattern and the haptic feedback");
    }

    private static Vibrator vibrator(Context context) {
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = context.getSystemService(VibratorManager.class);
            return manager == null ? null : manager.getDefaultVibrator();
        }
        return legacyVibrator(context);
    }

    @SuppressWarnings("deprecation")
    private static Vibrator legacyVibrator(Context context) {
        return context.getSystemService(Vibrator.class);
    }
}

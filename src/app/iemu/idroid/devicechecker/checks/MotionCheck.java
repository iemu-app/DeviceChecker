// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

/**
 * The motion sensors in motion: the person tilts and turns the device while
 * the readings show live. It passes once gravity has turned by 30° and the
 * gyroscope has seen at least 1.5 rad/s.
 */
public final class MotionCheck extends Check {
    private static final double TILT_DEGREES = 30;
    private static final double ROTATION_RAD_S = 1.5;
    private static final long TIMEOUT_MS = 60_000;

    public MotionCheck() {
        super("motion", Section.AUDIO, R.string.check_motion, R.string.check_motion_desc, Kind.INTERACTIVE);
    }

    /** Tracks how far gravity turned from the first samples and the fastest rotation. */
    private static final class Tracker extends MotionSensors {
        final float[] gravity = new float[3];
        final float[] first = new float[3];
        int firstCount;
        double maxTilt;

        Tracker(SensorManager manager) {
            super(manager);
        }

        @Override
        void onSample(int type, float[] values) {
            if (type != Sensor.TYPE_ACCELEROMETER) return;
            for (int i = 0; i < 3; i++) gravity[i] = gravity[i] * 0.8f + values[i] * 0.2f;
            if (firstCount < 10) {
                for (int i = 0; i < 3; i++) first[i] += values[i] / 10f;
                firstCount++;
                if (firstCount < 10) return;
            }
            double dot = 0;
            double a = 0;
            double c = 0;
            for (int i = 0; i < 3; i++) {
                dot += first[i] * gravity[i];
                a += first[i] * first[i];
                c += gravity[i] * gravity[i];
            }
            if (a > 0 && c > 0) {
                double cos = Math.max(-1, Math.min(1, dot / Math.sqrt(a * c)));
                maxTilt = Math.max(maxTilt, Math.toDegrees(Math.acos(cos)));
            }
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Tracker tracker = new Tracker(context.getSystemService(SensorManager.class));
        if (!tracker.any()) return b.skip("No accelerometer or gyroscope");
        PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(R.string.motion_prompt))
                .no(R.string.answer_no_change).build());
        Answer answer = null;
        boolean moved = false;
        long start = SystemClock.elapsedRealtime();
        tracker.start();
        try {
            while (SystemClock.elapsedRealtime() - start < TIMEOUT_MS) {
                answer = prompt.await(200);
                if (answer != null) break;
                double tilt;
                double spin;
                String accel;
                String gyro;
                synchronized (tracker) {
                    tilt = tracker.maxTilt;
                    spin = tracker.rotation.maxMagnitude;
                    accel = vector(tracker.acceleration.latest, tracker.acceleration.events);
                    gyro = vector(tracker.rotation.latest, tracker.rotation.events);
                }
                prompt.setLive(context.getString(R.string.motion_live, Fmt.f0(tilt), Fmt.f1(spin), accel, gyro));
                boolean gyroOk = tracker.gyroscope == null || spin >= ROTATION_RAD_S;
                boolean tiltOk = tracker.accelerometer == null || tilt >= TILT_DEGREES;
                if (gyroOk && tiltOk) {
                    moved = true;
                    break;
                }
            }
        } finally {
            prompt.complete(Answer.EVENT);
            tracker.close();
        }
        synchronized (tracker) {
            b.metric("max_tilt_degrees", tracker.maxTilt).metric("max_rotation_rad_s", tracker.rotation.maxMagnitude)
                    .metric("accelerometer_events", tracker.acceleration.events)
                    .metric("gyroscope_events", tracker.rotation.events)
                    .metric("seconds", (SystemClock.elapsedRealtime() - start) / 1000);
            b.key(Fmt.f0(tracker.maxTilt) + "° · " + Fmt.f1(tracker.rotation.maxMagnitude) + " rad/s");
        }
        if (moved) return b.pass("The readings followed the movement");
        if (answer == Answer.SKIP) return b.skip("Skipped by the person");
        if (tracker.acceleration.events == 0 && tracker.rotation.events == 0) {
            return b.fail("No sensor events: turn on Gyroscope in iDroid Emu, then run the check again");
        }
        return b.fail(answer == Answer.NO ? "The person says the readings did not follow the movement"
                : "Not enough movement seen within " + TIMEOUT_MS / 1000 + " s");
    }

    private static String vector(float[] v, int events) {
        if (events == 0) return "—";
        return Fmt.f2(v[0]) + ", " + Fmt.f2(v[1]) + ", " + Fmt.f2(v[2]);
    }
}

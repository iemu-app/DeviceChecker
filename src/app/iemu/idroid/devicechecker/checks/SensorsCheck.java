// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

/**
 * The motion sensors at rest: two seconds of accelerometer and gyroscope
 * with the device lying still. The event rates show the bridge from Core
 * Motion; at rest the acceleration must be gravity, about 9.8 m/s².
 */
public final class SensorsCheck extends Check {
    private static final double GRAVITY = 9.81;
    private static final double TOLERANCE = 1.5;

    public SensorsCheck() {
        super("sensors", Section.AUDIO, R.string.check_sensors, R.string.check_sensors_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        SensorManager manager = context.getSystemService(SensorManager.class);
        for (Sensor sensor : manager.getSensorList(Sensor.TYPE_ALL)) {
            b.line("sensor: type %s, %s", sensor.getStringType(), MotionSensors.describe(sensor));
        }
        MotionSensors sensors = new MotionSensors(manager);
        b.metric("accelerometer", MotionSensors.describe(sensors.accelerometer))
                .metric("gyroscope", MotionSensors.describe(sensors.gyroscope));
        if (!sensors.any()) return b.skip("No accelerometer or gyroscope");
        Answer ready = reporter.ask(Prompt.action(context.getString(R.string.sensors_prompt), R.string.answer_start).build());
        if (ready != Answer.YES) return b.skip("Skipped by the person");

        reporter.progress(context.getString(R.string.sensors_progress));
        sensors.start();
        try {
            reporter.sleep(2000);
        } finally {
            sensors.close();
        }
        MotionSensors.Stream acceleration = sensors.acceleration;
        MotionSensors.Stream rotation = sensors.rotation;
        synchronized (sensors) {
            b.metric("accelerometer_events", acceleration.events).metric("accelerometer_rate_hz", acceleration.rateHz())
                    .metric("acceleration_mean_m_s2", acceleration.meanMagnitude())
                    .metric("gyroscope_events", rotation.events).metric("gyroscope_rate_hz", rotation.rateHz())
                    .metric("rotation_mean_rad_s", rotation.meanMagnitude());
        }
        b.line("At rest the acceleration should be %s ± %s m/s².", Fmt.f2(GRAVITY), Fmt.f1(TOLERANCE));
        if (acceleration.events == 0 && rotation.events == 0) {
            return b.fail("No sensor events in 2 s: turn on Gyroscope in iDroid Emu, then run the check again");
        }
        b.key(Fmt.f0(acceleration.rateHz()) + " Hz · " + Fmt.f2(acceleration.meanMagnitude()) + " m/s²");
        String summary = String.format(java.util.Locale.ROOT, "Accelerometer %s Hz, %s m/s²; gyroscope %s",
                Fmt.f0(acceleration.rateHz()), Fmt.f2(acceleration.meanMagnitude()),
                sensors.gyroscope == null ? "absent" : Fmt.f0(rotation.rateHz()) + " Hz");
        if (sensors.accelerometer != null && acceleration.events == 0) return b.fail(summary + "; the accelerometer sent nothing");
        if (sensors.gyroscope != null && rotation.events == 0) return b.fail(summary + "; the gyroscope sent nothing");
        if (sensors.accelerometer != null && Math.abs(acceleration.meanMagnitude() - GRAVITY) > TOLERANCE) {
            return b.fail(summary + "; at rest it should be about 9.8 m/s² (was the device moving?)");
        }
        return b.pass(summary);
    }
}

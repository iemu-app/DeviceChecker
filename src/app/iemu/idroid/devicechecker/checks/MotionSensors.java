// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;

/**
 * The accelerometer and the gyroscope, listened to on their own thread. On
 * iDroid both carry samples only while iDroid Emu's Gyroscope switch is on.
 */
class MotionSensors implements SensorEventListener, AutoCloseable {
    /** What one sensor delivered; read under the owner's lock. */
    static final class Stream {
        int events;
        long firstNs;
        long lastNs;
        final float[] latest = new float[3];
        double magnitudeSum;
        double maxMagnitude;

        double rateHz() {
            return events > 1 && lastNs > firstNs ? (events - 1) / ((lastNs - firstNs) / 1e9) : 0;
        }

        double meanMagnitude() {
            return events > 0 ? magnitudeSum / events : 0;
        }
    }

    final Sensor accelerometer;
    final Sensor gyroscope;
    final Stream acceleration = new Stream();
    final Stream rotation = new Stream();
    private final SensorManager mManager;
    private HandlerThread mThread;

    MotionSensors(SensorManager manager) {
        mManager = manager;
        accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        gyroscope = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
    }

    boolean any() {
        return accelerometer != null || gyroscope != null;
    }

    /** Starts listening at 100 Hz, the sensors' fastest rate on iDroid. */
    void start() {
        mThread = new HandlerThread("sensors");
        mThread.start();
        Handler handler = new Handler(mThread.getLooper());
        if (accelerometer != null) mManager.registerListener(this, accelerometer, 10_000, handler);
        if (gyroscope != null) mManager.registerListener(this, gyroscope, 10_000, handler);
    }

    @Override
    public void close() {
        mManager.unregisterListener(this);
        if (mThread != null) mThread.quitSafely();
    }

    @Override
    public synchronized void onSensorChanged(SensorEvent event) {
        Stream stream = event.sensor.getType() == Sensor.TYPE_ACCELEROMETER ? acceleration : rotation;
        if (stream.events == 0) stream.firstNs = event.timestamp;
        stream.lastNs = event.timestamp;
        stream.events++;
        System.arraycopy(event.values, 0, stream.latest, 0, 3);
        double magnitude = Math.sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1]
                + event.values[2] * event.values[2]);
        stream.magnitudeSum += magnitude;
        stream.maxMagnitude = Math.max(stream.maxMagnitude, magnitude);
        onSample(event.sensor.getType(), event.values);
    }

    /** For subclasses that look at each sample, called under the lock. */
    void onSample(int type, float[] values) {
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    static String describe(Sensor sensor) {
        return sensor == null ? "none" : sensor.getName() + " (" + sensor.getVendor() + ", min delay "
                + sensor.getMinDelay() + " µs, range " + sensor.getMaximumRange() + ")";
    }
}

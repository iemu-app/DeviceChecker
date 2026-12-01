// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.MainActivity;
import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.Session;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Tokens;

/**
 * Android's notifications are the device's: one is posted, must appear on
 * iOS, and tapping it there must come back to the app (its content intent
 * carries a token the app recognizes).
 */
public final class NotificationCheck extends Check {
    private static final String CHANNEL = "checks";
    private static final int ID = 1;
    private static final long TAP_TIMEOUT_MS = 180_000;

    public NotificationCheck() {
        super("notification", Section.IOS, R.string.check_notification, R.string.check_notification_desc, Kind.MANUAL);
    }

    @Override
    public String[] permissions() {
        return Build.VERSION.SDK_INT >= 33 ? new String[] {Manifest.permission.POST_NOTIFICATIONS} : NO_PERMISSIONS;
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        b.metric("notifications_enabled", manager.areNotificationsEnabled());
        if (!manager.areNotificationsEnabled()) return b.skip("Notifications are off for DeviceChecker in Android's settings");
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT));
        String token = Tokens.token(4);
        Intent tap = new Intent(context, MainActivity.class).setAction(MainActivity.ACTION_NOTIFICATION_TAP)
                .putExtra(MainActivity.EXTRA_TOKEN, token).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(context, 1, tap, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(ID, new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.notification_title))
                .setContentText(context.getString(R.string.notification_text, token))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
        b.metric("token", token);
        try {
            Answer appeared = reporter.ask(Prompt.question(context.getString(R.string.notification_question, token)).build());
            b.metric("appeared_on_ios", appeared.name().toLowerCase(java.util.Locale.ROOT));
            if (appeared == Answer.NO) return b.fail("The notification did not appear on iOS");
            if (appeared == Answer.SKIP) return b.skip("Skipped by the person");

            Session session = Session.get(context);
            PromptHandle prompt = reporter.show(Prompt.waiting(context.getString(R.string.notification_tap_prompt)).build());
            long start = SystemClock.elapsedRealtime();
            boolean tapped = false;
            Answer answer = null;
            while (SystemClock.elapsedRealtime() - start < TAP_TIMEOUT_MS) {
                answer = prompt.await(500);
                if (token.equals(session.notificationTap())) {
                    tapped = true;
                    break;
                }
                if (answer != null) break;
            }
            prompt.complete(Answer.EVENT);
            b.metric("tap_arrived", tapped);
            if (tapped) {
                b.metric("tap_seconds", (SystemClock.elapsedRealtime() - start) / 1000);
                b.key("appeared · tap came back");
                return b.pass("The notification appeared on iOS, and tapping it opened DeviceChecker");
            }
            b.key("appeared · no tap");
            if (answer == Answer.SKIP) return b.warn("The notification appeared on iOS; tapping it was not tried");
            return b.fail("The notification appeared on iOS, but tapping it did not reach DeviceChecker within "
                    + TAP_TIMEOUT_MS / 1000 + " s");
        } finally {
            manager.cancel(ID);
        }
    }
}

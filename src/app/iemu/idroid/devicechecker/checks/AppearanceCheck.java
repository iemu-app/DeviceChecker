// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.CancellationSignal;
import android.provider.Settings;
import android.text.format.DateFormat;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.ScreenTask;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.SystemSettings;

import java.util.Date;
import java.util.TimeZone;

/**
 * iOS settings Android follows: dark mode, languages, text size and 24-Hour
 * Time come from iDroid Emu, the time zone from the boot. The check shows
 * what Android has and the person compares it with iOS's Settings.
 */
public final class AppearanceCheck extends Check {
    public AppearanceCheck() {
        super("appearance", Section.IOS, R.string.check_appearance, R.string.check_appearance_desc, Kind.MANUAL);
    }

    @Override
    public Result run(final Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        Configuration configuration = reporter.onScreen(new ScreenTask<Configuration>() {
            @Override
            public Configuration run(Activity activity) {
                return new Configuration(activity.getResources().getConfiguration());
            }
        });
        boolean dark = (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        String locales = configuration.getLocales().toLanguageTags();
        boolean hour24 = DateFormat.is24HourFormat(context);
        TimeZone zone = TimeZone.getDefault();
        int offsetMinutes = zone.getOffset(System.currentTimeMillis()) / 60_000;
        String offset = String.format(java.util.Locale.ROOT, "UTC%+d:%02d", offsetMinutes / 60, Math.abs(offsetMinutes % 60));
        Date now = new Date();
        String time = DateFormat.getTimeFormat(context).format(now);
        b.metric("dark_mode", dark).metric("locales", locales).metric("font_scale", configuration.fontScale)
                .metric("hour24", hour24)
                .metric("settings_time_12_24", SystemSettings.system(context.getContentResolver(), Settings.System.TIME_12_24))
                .metric("time_zone", zone.getID() + " (" + offset + ")")
                .metric("time_shown", time + ", " + DateFormat.getDateFormat(context).format(now));
        String values = context.getString(R.string.appearance_values,
                context.getString(dark ? R.string.value_on : R.string.value_off), locales,
                Fmt.f2(configuration.fontScale) + "×", context.getString(hour24 ? R.string.value_on : R.string.value_off),
                zone.getID() + " (" + offset + ")", time);
        Answer answer = reporter.ask(Prompt.question(context.getString(R.string.appearance_question)).hint(values).build());
        b.key((dark ? "dark" : "light") + " · " + locales + " · " + Fmt.f2(configuration.fontScale) + "×");
        return answered(answer, b, "Android's appearance, languages, text size, clock and time zone match iOS",
                "Something differs from iOS's settings (see the values)");
    }
}

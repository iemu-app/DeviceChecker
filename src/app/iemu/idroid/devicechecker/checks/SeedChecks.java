// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.CancellationSignal;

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
import app.iemu.idroid.devicechecker.core.Status;
import app.iemu.idroid.devicechecker.guide.BootState;

import java.util.ArrayList;
import java.util.List;

/**
 * The release's seeds: ordinary applications the host places in /data before
 * Android's first boot, which Android adopts as user installs. A seed is
 * deletable like any app and stays deleted until the guest's data is erased.
 */
public final class SeedChecks {
    static final String DUCKDUCKGO = "com.duckduckgo.mobile.android";
    private static final String UNINSTALL_ID = "build_seed_uninstall";

    private SeedChecks() {
    }

    /** Where the host places a package seed's APK; PackageManager keeps it there until an update. */
    static String seedApk(String packageName) {
        return "/data/app/~~idroid-" + packageName + "/" + packageName + "-idroid/base.apk";
    }

    /** The installed package's information, or null when it is not installed. */
    static ApplicationInfo installed(Context context, String packageName) {
        try {
            return context.getPackageManager().getApplicationInfo(packageName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static boolean system(ApplicationInfo info) {
        return (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    static String describe(ApplicationInfo info) {
        if (info == null) return "not installed";
        return (system(info) ? "system app at " : "user app at ") + info.sourceDir;
    }

    /** The uninstall step's result when it saw DuckDuckGo go, else null. */
    private static Result uninstalled(Context context) {
        Result result = Session.get(context).store().result(UNINSTALL_ID);
        return result != null && result.status == Status.PASS ? result : null;
    }

    /** Waits for the person while polling DuckDuckGo; the prompt ends by itself once it is (un)installed as wanted. */
    private static Answer awaitDuckDuckGo(Context context, Reporter reporter, Prompt prompt, boolean wantInstalled)
            throws InterruptedException {
        PromptHandle handle = reporter.show(prompt);
        try {
            Answer answer;
            while ((answer = handle.await(1000)) == null) {
                if ((installed(context, DUCKDUCKGO) != null) == wantInstalled) {
                    handle.complete(Answer.EVENT);
                    return Answer.EVENT;
                }
            }
            return answer;
        } finally {
            handle.complete(Answer.SKIP);
        }
    }

    /** DuckDuckGo, DeviceChecker and the KernelSU manager are user apps in the folders the host placed. */
    public static final class Installed extends Check {
        public Installed() {
            super("build_seeds", Section.BUILD, R.string.check_build_seeds, R.string.check_build_seeds_desc,
                    Kind.AUTOMATIC);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) {
            Result.Builder b = Result.builder();
            String[][] seeds = {
                    {DUCKDUCKGO, "DuckDuckGo", "duckduckgo"},
                    {context.getPackageName(), "DeviceChecker", "devicechecker"},
                    {BootState.MANAGER, "The KernelSU manager", "kernelsu_manager"},
            };
            List<String> problems = new ArrayList<>();
            int seeded = 0;
            for (String[] seed : seeds) {
                ApplicationInfo info = installed(context, seed[0]);
                b.metric(seed[2], describe(info));
                b.line("%s (%s): %s", seed[1], seed[0], describe(info));
                if (info == null) {
                    problems.add(seed[1] + " is not installed");
                } else if (system(info)) {
                    problems.add(seed[1] + " is a system app");
                } else if (!seedApk(seed[0]).equals(info.sourceDir)) {
                    problems.add(seed[1] + " is not in its seed folder (" + info.sourceDir + ")");
                } else {
                    seeded++;
                }
            }
            b.key(seeded + "/" + seeds.length + " seeded");
            if (!problems.isEmpty()) return b.fail(String.join("; ", problems));
            return b.pass("DuckDuckGo, DeviceChecker and the KernelSU manager are user apps in the folders the host placed them in");
        }
    }

    /** The person uninstalls DuckDuckGo from the launcher, like any app. */
    public static final class Uninstall extends Check {
        public Uninstall() {
            super(UNINSTALL_ID, Section.BUILD, R.string.check_build_seed_uninstall,
                    R.string.check_build_seed_uninstall_desc, Kind.INTERACTIVE);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
            Result.Builder b = Result.builder();
            ApplicationInfo before = installed(context, DUCKDUCKGO);
            b.metric("before", describe(before));
            if (before == null) return b.skip("DuckDuckGo is not installed, so there is nothing to uninstall");
            Answer answer = awaitDuckDuckGo(context, reporter,
                    Prompt.action(context.getString(R.string.build_seed_uninstall_prompt), R.string.answer_done).build(),
                    false);
            boolean gone = installed(context, DUCKDUCKGO) == null;
            if (!gone && answer == Answer.SKIP) return b.skip("Skipped by the person");
            // The next step needs a boot after this one.
            b.metric("boot_count", BootState.bootCount(context));
            if (!gone) return b.fail("DuckDuckGo is still installed after the person uninstalled it");
            return b.pass("DuckDuckGo uninstalled from the launcher like any app");
        }
    }

    /** After a restart, the DuckDuckGo the person uninstalled is still gone: the host did not place it again. */
    public static final class StaysGone extends Check {
        public StaysGone() {
            super("build_seed_gone", Section.BUILD, R.string.check_build_seed_gone, R.string.check_build_seed_gone_desc,
                    Kind.AUTOMATIC);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) {
            Result.Builder b = Result.builder();
            Result uninstall = uninstalled(context);
            if (uninstall == null) return b.skip("Needs DuckDuckGo uninstalled by the step before");
            Object then = uninstall.metrics.get("boot_count");
            int uninstalledIn = then instanceof Number ? ((Number) then).intValue() : -1;
            int now = BootState.bootCount(context);
            b.metric("uninstalled_in_boot", uninstalledIn).metric("boot", now);
            if (uninstalledIn < 0 || now < 0) return b.skip("Android's boot count is unreadable");
            if (now <= uninstalledIn) return b.skip("Needs a restart after DuckDuckGo was uninstalled");
            ApplicationInfo info = installed(context, DUCKDUCKGO);
            b.metric("duckduckgo", describe(info));
            if (info == null) return b.pass("DuckDuckGo stayed uninstalled after the restart");
            if (seedApk(DUCKDUCKGO).equals(info.sourceDir)) {
                return b.fail("DuckDuckGo came back after the restart: the host placed the seed again");
            }
            return b.warn("DuckDuckGo is installed again, not in the seed folder: installed by hand since?");
        }
    }

    /** Optionally, the person installs DuckDuckGo again by hand, as an ordinary app. */
    public static final class Reinstall extends Check {
        public Reinstall() {
            super("build_seed_reinstall", Section.BUILD, R.string.check_build_seed_reinstall,
                    R.string.check_build_seed_reinstall_desc, Kind.INTERACTIVE);
        }

        @Override
        public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
            Result.Builder b = Result.builder();
            ApplicationInfo info = installed(context, DUCKDUCKGO);
            if (info != null && uninstalled(context) == null) {
                b.metric("duckduckgo", describe(info));
                return b.skip("DuckDuckGo was not uninstalled in this test");
            }
            if (info == null) {
                Answer answer = awaitDuckDuckGo(context, reporter,
                        Prompt.action(context.getString(R.string.build_seed_reinstall_prompt), R.string.answer_done)
                                .hint(context.getString(R.string.build_seed_reinstall_hint)).build(),
                        true);
                info = installed(context, DUCKDUCKGO);
                if (info == null) {
                    if (answer == Answer.SKIP) return b.skip("Skipped by the person: DuckDuckGo stays uninstalled");
                    return b.fail("DuckDuckGo is not installed after the person installed it again");
                }
            }
            b.metric("duckduckgo", describe(info));
            if (system(info)) return b.fail("DuckDuckGo came back as a system app");
            if (seedApk(DUCKDUCKGO).equals(info.sourceDir)) {
                return b.fail("DuckDuckGo is back in the seed folder: the host placed it, not the person");
            }
            return b.pass("DuckDuckGo installed again by hand as an ordinary app");
        }
    }
}

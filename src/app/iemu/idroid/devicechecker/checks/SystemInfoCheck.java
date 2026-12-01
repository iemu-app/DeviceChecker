// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.PowerManager;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.webkit.WebView;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.report.ReportBuilder;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Hashes;
import app.iemu.idroid.devicechecker.util.Shell;
import app.iemu.idroid.devicechecker.util.SystemSettings;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the device is: the build, CPU, memory, display, the iDroid build
 * configuration, graphics features and properties, boot timing, and whether
 * Play services present Google's certificate (microG's signature spoofing).
 */
public final class SystemInfoCheck extends Check {
    /** SHA-256 of Google's Play services signing certificate. */
    private static final String GOOGLE_CERTIFICATE = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83";
    private static final String[] PROPERTIES = {"debug.hwui.renderer", "ro.hardware.egl", "ro.hardware.vulkan",
        "ro.hardware.gralloc", "ro.opengles.version", "ro.product.cpu.abilist", "dalvik.vm.usejit",
        "pm.dexopt.install", "persist.sys.timezone"};

    public SystemInfoCheck() {
        super("system", Section.SYSTEM, R.string.check_system, R.string.check_system_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        b.metric("manufacturer", Build.MANUFACTURER).metric("brand", Build.BRAND).metric("model", Build.MODEL)
                .metric("device", Build.DEVICE).metric("product", Build.PRODUCT).metric("fingerprint", Build.FINGERPRINT)
                .metric("android", Build.VERSION.RELEASE).metric("sdk", Build.VERSION.SDK_INT)
                .metric("build_type", Build.TYPE).metric("incremental", Build.VERSION.INCREMENTAL)
                .metric("security_patch", Build.VERSION.SECURITY_PATCH)
                .metric("kernel", System.getProperty("os.version"));
        if (Build.VERSION.SDK_INT >= 31) {
            b.metric("soc", Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL)
                    .metric("media_performance_class", Build.VERSION.MEDIA_PERFORMANCE_CLASS);
        }
        String procVersion = Shell.read("/proc/version", 4096);
        if (procVersion != null) b.line("/proc/version: " + procVersion.trim());

        int cpus = Runtime.getRuntime().availableProcessors();
        b.metric("cpu_count", cpus).metric("abis", String.join(",", Build.SUPPORTED_ABIS))
                .metric("process_64bit", Process.is64Bit());

        ActivityManager activities = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        activities.getMemoryInfo(memory);
        long ramMb = memory.totalMem >> 20;
        b.metric("ram_total_mb", ramMb).metric("ram_available_mb", memory.availMem >> 20)
                .metric("ram_low", memory.lowMemory).metric("low_ram_device", activities.isLowRamDevice())
                .metric("heap_class_mb", activities.getMemoryClass())
                .metric("large_heap_class_mb", activities.getLargeMemoryClass());
        int gles = activities.getDeviceConfigurationInfo().reqGlEsVersion;
        b.metric("gles_version", (gles >> 16) + "." + (gles & 0xffff));

        display(context, b);
        storage("data", context.getFilesDir(), b);
        storage("sdcard", context.getExternalFilesDir(null), b);

        String config = Shell.read(ReportBuilder.BUILD_CONFIG, 64 * 1024);
        String revision = Shell.read(ReportBuilder.REVISION, 4096);
        b.metric("idroid_revision", revision == null ? "(not readable)" : revision.trim());
        b.line("%s:\n%s", ReportBuilder.BUILD_CONFIG, config == null ? "(not readable)" : config.trim());

        PowerManager power = context.getSystemService(PowerManager.class);
        b.metric("thermal_status", thermal(power.getCurrentThermalStatus()));
        float headroom = power.getThermalHeadroom(10);
        b.metric("thermal_headroom_10s", Float.isNaN(headroom) ? "unknown" : Fmt.f2(headroom));

        PackageInfo webView = WebView.getCurrentWebViewPackage();
        b.metric("webview_provider", webView == null ? "none" : webView.packageName + " " + webView.versionName);

        features(context, b);
        for (String property : PROPERTIES) b.metric("prop " + property, Shell.getprop(property));
        boot(context, b);

        PackageManager packages = context.getPackageManager();
        String gms = playServices(packages, "com.google.android.gms", b);
        playServices(packages, "com.android.vending", b);

        b.key("Android " + Build.VERSION.RELEASE + " · " + cpus + " CPUs · " + ramMb + " MB");
        return b.info(Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (API "
                + Build.VERSION.SDK_INT + "), " + cpus + " CPUs, " + ramMb + " MB RAM; Play services: " + gms);
    }

    private static void display(Context context, Result.Builder b) {
        Display display = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            b.metric("display", "none");
            return;
        }
        Display.Mode mode = display.getMode();
        b.metric("display_mode", mode.getPhysicalWidth() + "x" + mode.getPhysicalHeight() + " @ "
                + Fmt.f1(mode.getRefreshRate()) + " Hz");
        b.metric("refresh_rate_hz", display.getRefreshRate());
        StringBuilder modes = new StringBuilder();
        for (Display.Mode m : display.getSupportedModes()) {
            modes.append(modes.length() == 0 ? "" : ", ").append(m.getPhysicalWidth()).append('x')
                    .append(m.getPhysicalHeight()).append('@').append(Fmt.f1(m.getRefreshRate()));
        }
        b.metric("display_modes", modes.toString());
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        b.metric("density_dpi", metrics.densityDpi).metric("density", metrics.density)
                .metric("rotation", display.getRotation() * 90);
    }

    private static void storage(String name, File dir, Result.Builder b) {
        if (dir == null) {
            b.metric(name + "_free_mb", "unavailable");
            return;
        }
        StatFs stat = new StatFs(dir.getPath());
        b.metric(name + "_free_mb", stat.getAvailableBytes() >> 20).metric(name + "_total_mb", stat.getTotalBytes() >> 20);
    }

    private static void features(Context context, Result.Builder b) {
        PackageManager packages = context.getPackageManager();
        List<String> graphics = new ArrayList<>();
        for (FeatureInfo feature : packages.getSystemAvailableFeatures()) {
            String name = feature.name;
            if (name == null) continue;
            if (name.equals(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)) {
                int v = feature.version;
                b.metric("vulkan_version", (v >> 22) + "." + ((v >> 12) & 0x3ff) + "." + (v & 0xfff));
            } else if (name.equals(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)) {
                b.metric("vulkan_level", feature.version);
            } else if (name.equals(PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE)) {
                b.metric("vulkan_compute", feature.version);
            }
            if (name.contains("vulkan") || name.contains("opengles")) graphics.add(name + "=" + feature.version);
        }
        b.line("Graphics features: " + (graphics.isEmpty() ? "none" : String.join(", ", graphics)));
        String[] hardware = {PackageManager.FEATURE_CAMERA_ANY, PackageManager.FEATURE_MICROPHONE,
            PackageManager.FEATURE_LOCATION_GPS, PackageManager.FEATURE_LOCATION_NETWORK,
            PackageManager.FEATURE_SENSOR_ACCELEROMETER, PackageManager.FEATURE_SENSOR_GYROSCOPE,
            PackageManager.FEATURE_WIFI, PackageManager.FEATURE_TELEPHONY, PackageManager.FEATURE_BLUETOOTH,
            PackageManager.FEATURE_PICTURE_IN_PICTURE, PackageManager.FEATURE_WEBVIEW};
        StringBuilder present = new StringBuilder();
        for (String feature : hardware) {
            present.append(present.length() == 0 ? "" : ", ").append(feature.replace("android.hardware.", "")
                    .replace("android.software.", "")).append('=').append(Fmt.yesNo(packages.hasSystemFeature(feature)));
        }
        b.line("Features: " + present);
    }

    /** Boot timing as far as an app can read it: init's ro.boottime.* properties, uptime and the boot id. */
    private static void boot(Context context, Result.Builder b) {
        b.metric("uptime_s", SystemClock.uptimeMillis() / 1000).metric("elapsed_realtime_s", SystemClock.elapsedRealtime() / 1000);
        String bootId = Shell.read("/proc/sys/kernel/random/boot_id", 64);
        // The first eight characters are enough to compare two boots in one report.
        b.metric("boot_id", bootId == null ? "(not readable)" : bootId.trim().substring(0, Math.min(8, bootId.trim().length())));
        b.metric("boot_count", SystemSettings.globalInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1));
        StringBuilder props = new StringBuilder();
        for (Map.Entry<String, String> prop : Shell.props().entrySet()) {
            String name = prop.getKey();
            boolean boottime = name.startsWith("ro.boottime.");
            if (boottime || name.startsWith("sys.boot") || name.startsWith("dev.boot") || name.startsWith("ro.boot.boot")
                    || name.startsWith("sys.system_server.") || name.equals("ro.runtime.firstboot")) {
                String value = prop.getValue();
                if (boottime) {
                    try {
                        value = value + " ns (" + Fmt.f2(Long.parseLong(value) / 1e9) + " s)";
                    } catch (NumberFormatException ignored) {
                        // Shown as it is.
                    }
                }
                props.append(name).append(" = ").append(value).append('\n');
            }
        }
        b.line("Boot properties:\n" + (props.length() == 0 ? "(none readable)" : props.toString().trim()));
    }

    /** Play services and the Play Store: version and the certificate they present. Returns a summary. */
    private static String playServices(PackageManager packages, String name, Result.Builder b) {
        PackageInfo info;
        try {
            info = packageInfo(packages, name, PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            b.metric(name, "not installed");
            return "not installed";
        }
        List<String> certificates = new ArrayList<>();
        SigningInfo signing = info.signingInfo;
        Signature[] signatures = signing == null ? new Signature[0]
                : signing.hasMultipleSigners() ? signing.getApkContentsSigners() : signing.getSigningCertificateHistory();
        for (Signature signature : signatures) certificates.add(Hashes.sha256(signature.toByteArray()));
        boolean presents = certificates.contains(GOOGLE_CERTIFICATE);
        boolean has = packages.hasSigningCertificate(name, Fmt.unhex(GOOGLE_CERTIFICATE), PackageManager.CERT_INPUT_SHA256);
        Bundle meta = info.applicationInfo == null ? null : info.applicationInfo.metaData;
        boolean fake = meta != null && meta.containsKey("fake-signature");
        String spoofed = presents && fake ? "yes" : "no";
        b.metric(name + " version", info.versionName + " (" + info.getLongVersionCode() + ")");
        b.metric(name + " path", info.applicationInfo == null ? "unknown" : info.applicationInfo.sourceDir);
        b.metric(name + " certificates", certificates.isEmpty() ? "none" : String.join(",", certificates));
        b.metric(name + " presents Google certificate", presents);
        b.metric(name + " hasSigningCertificate(Google)", has);
        b.metric(name + " spoofed Google certificate", spoofed);
        return String.format(Locale.ROOT, "%s %s, spoofed Google certificate: %s", name, info.versionName, spoofed);
    }

    private static PackageInfo packageInfo(PackageManager packages, String name, int flags)
            throws PackageManager.NameNotFoundException {
        if (Build.VERSION.SDK_INT >= 33) return packages.getPackageInfo(name, PackageManager.PackageInfoFlags.of(flags));
        return legacyPackageInfo(packages, name, flags);
    }

    @SuppressWarnings("deprecation")
    private static PackageInfo legacyPackageInfo(PackageManager packages, String name, int flags)
            throws PackageManager.NameNotFoundException {
        return packages.getPackageInfo(name, flags);
    }

    private static String thermal(int status) {
        switch (status) {
            case PowerManager.THERMAL_STATUS_NONE: return "none";
            case PowerManager.THERMAL_STATUS_LIGHT: return "light";
            case PowerManager.THERMAL_STATUS_MODERATE: return "moderate";
            case PowerManager.THERMAL_STATUS_SEVERE: return "severe";
            case PowerManager.THERMAL_STATUS_CRITICAL: return "critical";
            case PowerManager.THERMAL_STATUS_EMERGENCY: return "emergency";
            case PowerManager.THERMAL_STATUS_SHUTDOWN: return "shutdown";
            default: return "unknown (" + status + ")";
        }
    }
}

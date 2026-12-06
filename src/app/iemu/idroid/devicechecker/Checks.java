// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import app.iemu.idroid.devicechecker.checks.AacCheck;
import app.iemu.idroid.devicechecker.checks.AppearanceCheck;
import app.iemu.idroid.devicechecker.checks.BackgroundCheck;
import app.iemu.idroid.devicechecker.checks.BuildModeChecks;
import app.iemu.idroid.devicechecker.checks.BuildQuestionCheck;
import app.iemu.idroid.devicechecker.checks.CameraPhotoCheck;
import app.iemu.idroid.devicechecker.checks.CameraVideoCheck;
import app.iemu.idroid.devicechecker.checks.ClearKeyCheck;
import app.iemu.idroid.devicechecker.checks.ClipboardFromIosCheck;
import app.iemu.idroid.devicechecker.checks.ClipboardToIosCheck;
import app.iemu.idroid.devicechecker.checks.CodecsCheck;
import app.iemu.idroid.devicechecker.checks.CpuCheck;
import app.iemu.idroid.devicechecker.checks.FilesCheck;
import app.iemu.idroid.devicechecker.checks.GpuCheck;
import app.iemu.idroid.devicechecker.checks.H264DecodeCheck;
import app.iemu.idroid.devicechecker.checks.H264EncodeCheck;
import app.iemu.idroid.devicechecker.checks.KeyboardDeleteCheck;
import app.iemu.idroid.devicechecker.checks.HevcDecodeCheck;
import app.iemu.idroid.devicechecker.checks.KeyboardCheck;
import app.iemu.idroid.devicechecker.checks.LanListenerCheck;
import app.iemu.idroid.devicechecker.checks.LocationCheck;
import app.iemu.idroid.devicechecker.checks.MediaScanCheck;
import app.iemu.idroid.devicechecker.checks.MemoryCheck;
import app.iemu.idroid.devicechecker.checks.MicrophoneCheck;
import app.iemu.idroid.devicechecker.checks.MotionCheck;
import app.iemu.idroid.devicechecker.checks.NetworkCheck;
import app.iemu.idroid.devicechecker.checks.NetworkMeteredCheck;
import app.iemu.idroid.devicechecker.checks.NotificationCheck;
import app.iemu.idroid.devicechecker.checks.NowPlayingCheck;
import app.iemu.idroid.devicechecker.checks.PictureInPictureCheck;
import app.iemu.idroid.devicechecker.checks.OpenLinkCheck;
import app.iemu.idroid.devicechecker.checks.PhotoExportCheck;
import app.iemu.idroid.devicechecker.checks.PhotoPickerCheck;
import app.iemu.idroid.devicechecker.checks.PreviewCheck;
import app.iemu.idroid.devicechecker.checks.RotationCheck;
import app.iemu.idroid.devicechecker.checks.ScreenCaptureCheck;
import app.iemu.idroid.devicechecker.checks.SeedChecks;
import app.iemu.idroid.devicechecker.checks.SensorsCheck;
import app.iemu.idroid.devicechecker.checks.ShareInCheck;
import app.iemu.idroid.devicechecker.checks.ShareOutCheck;
import app.iemu.idroid.devicechecker.checks.SpellCheckerCheck;
import app.iemu.idroid.devicechecker.checks.SpeakerCheck;
import app.iemu.idroid.devicechecker.checks.StorageCheck;
import app.iemu.idroid.devicechecker.checks.SystemInfoCheck;
import app.iemu.idroid.devicechecker.checks.UiCheck;
import app.iemu.idroid.devicechecker.checks.VibrationCheck;
import app.iemu.idroid.devicechecker.checks.VideoLayerCheck;
import app.iemu.idroid.devicechecker.checks.VideoPlaybackCheck;
import app.iemu.idroid.devicechecker.checks.VoiceOverCheck;
import app.iemu.idroid.devicechecker.checks.VpnConsentCheck;
import app.iemu.idroid.devicechecker.checks.WebViewCheck;
import app.iemu.idroid.devicechecker.checks.WebViewRegionCheck;
import app.iemu.idroid.devicechecker.core.Check;

import java.util.Arrays;
import java.util.List;

/**
 * Every check, in the order Run all runs them and the list shows them. Each
 * section's checks stay together: the list starts a heading wherever the
 * section changes.
 */
public final class Checks {
    private Checks() {
    }

    public static List<Check> all() {
        return Arrays.asList(
                // This build: the guided run's own steps (Guide), which also
                // runs some of the checks below.
                new SeedChecks.Installed(),
                BuildQuestionCheck.look(),
                new KeyboardDeleteCheck(),
                BuildQuestionCheck.sideKeys(),
                BuildQuestionCheck.voiceOverApps(),
                BuildQuestionCheck.captures(),
                BuildQuestionCheck.dailyUse(),
                BuildQuestionCheck.arm32(),
                BuildQuestionCheck.cellular(),
                new BuildModeChecks.BootTime(),
                new BuildModeChecks.RootFirstStart(),
                new BuildModeChecks.VpnMode(),
                new BuildModeChecks.VpnConsentInVpnMode(),
                new BuildModeChecks.RootOn(),
                new SeedChecks.ManagerReinstall(),
                new SeedChecks.Uninstall(),
                new SeedChecks.StaysGone(),
                new BuildModeChecks.NoNetwork(),
                new BuildModeChecks.RootOff(),
                new BuildModeChecks.StandardAgain(),
                new SeedChecks.Reinstall(),
                // System & performance
                new SystemInfoCheck(),
                new CpuCheck(),
                new MemoryCheck(),
                new StorageCheck(),
                // Graphics & media
                new GpuCheck(),
                new UiCheck(),
                new RotationCheck(),
                new H264DecodeCheck(),
                new HevcDecodeCheck(),
                new VideoPlaybackCheck(),
                new VideoLayerCheck(),
                new H264EncodeCheck(),
                new CodecsCheck(),
                new AacCheck(),
                new ClearKeyCheck(),
                // Audio & sensors
                new SpeakerCheck(),
                new MicrophoneCheck(),
                new VibrationCheck(),
                new SensorsCheck(),
                new MotionCheck(),
                new LocationCheck(),
                // iOS integration
                new CameraPhotoCheck(),
                new CameraVideoCheck(),
                new PhotoPickerCheck(),
                new PhotoExportCheck(),
                new FilesCheck(),
                new MediaScanCheck(),
                new PreviewCheck(),
                new ClipboardToIosCheck(),
                new ClipboardFromIosCheck(),
                new KeyboardCheck(),
                new SpellCheckerCheck(),
                new AppearanceCheck(),
                new VoiceOverCheck(),
                new OpenLinkCheck(),
                new ShareOutCheck(),
                new ShareInCheck(),
                new NotificationCheck(),
                new NowPlayingCheck(),
                new PictureInPictureCheck(),
                new WebViewCheck(),
                new WebViewRegionCheck(),
                new ScreenCaptureCheck(),
                // Network & background
                new NetworkCheck(),
                new NetworkMeteredCheck(),
                new VpnConsentCheck(),
                new LanListenerCheck(),
                new BackgroundCheck());
    }
}

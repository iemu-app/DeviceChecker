// SPDX-License-Identifier: Apache-2.0
package org.idroid.devicechecker;

import org.idroid.devicechecker.checks.AacCheck;
import org.idroid.devicechecker.checks.AppearanceCheck;
import org.idroid.devicechecker.checks.BackgroundCheck;
import org.idroid.devicechecker.checks.CameraPhotoCheck;
import org.idroid.devicechecker.checks.CameraVideoCheck;
import org.idroid.devicechecker.checks.ClearKeyCheck;
import org.idroid.devicechecker.checks.ClipboardFromIosCheck;
import org.idroid.devicechecker.checks.ClipboardToIosCheck;
import org.idroid.devicechecker.checks.CodecsCheck;
import org.idroid.devicechecker.checks.CpuCheck;
import org.idroid.devicechecker.checks.FilesCheck;
import org.idroid.devicechecker.checks.GpuCheck;
import org.idroid.devicechecker.checks.H264DecodeCheck;
import org.idroid.devicechecker.checks.H264EncodeCheck;
import org.idroid.devicechecker.checks.HevcDecodeCheck;
import org.idroid.devicechecker.checks.KeyboardCheck;
import org.idroid.devicechecker.checks.LanListenerCheck;
import org.idroid.devicechecker.checks.LocationCheck;
import org.idroid.devicechecker.checks.MediaScanCheck;
import org.idroid.devicechecker.checks.MemoryCheck;
import org.idroid.devicechecker.checks.MicrophoneCheck;
import org.idroid.devicechecker.checks.MotionCheck;
import org.idroid.devicechecker.checks.NetworkCheck;
import org.idroid.devicechecker.checks.NotificationCheck;
import org.idroid.devicechecker.checks.NowPlayingCheck;
import org.idroid.devicechecker.checks.PictureInPictureCheck;
import org.idroid.devicechecker.checks.OpenLinkCheck;
import org.idroid.devicechecker.checks.PhotoExportCheck;
import org.idroid.devicechecker.checks.PhotoPickerCheck;
import org.idroid.devicechecker.checks.PreviewCheck;
import org.idroid.devicechecker.checks.RotationCheck;
import org.idroid.devicechecker.checks.SensorsCheck;
import org.idroid.devicechecker.checks.ShareInCheck;
import org.idroid.devicechecker.checks.ShareOutCheck;
import org.idroid.devicechecker.checks.SpeakerCheck;
import org.idroid.devicechecker.checks.StorageCheck;
import org.idroid.devicechecker.checks.SystemInfoCheck;
import org.idroid.devicechecker.checks.UiCheck;
import org.idroid.devicechecker.checks.VibrationCheck;
import org.idroid.devicechecker.checks.VideoLayerCheck;
import org.idroid.devicechecker.checks.VideoPlaybackCheck;
import org.idroid.devicechecker.checks.WebViewCheck;
import org.idroid.devicechecker.checks.WebViewRegionCheck;
import org.idroid.devicechecker.core.Check;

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
                new AppearanceCheck(),
                new OpenLinkCheck(),
                new ShareOutCheck(),
                new ShareInCheck(),
                new NotificationCheck(),
                new NowPlayingCheck(),
                new PictureInPictureCheck(),
                new WebViewCheck(),
                new WebViewRegionCheck(),
                // Network & background
                new NetworkCheck(),
                new LanListenerCheck(),
                new BackgroundCheck());
    }
}

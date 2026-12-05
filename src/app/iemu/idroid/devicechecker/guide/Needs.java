// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.guide;

/**
 * What a group of guided steps needs of the boot it runs in: iDroid's
 * settings when the virtual machine started, and whether DeviceChecker saw
 * that boot finish. Each group has one Needs, so a guided run stops once per
 * change of settings, not once per step.
 */
public final class Needs {
    /** ro.boot.kernarium.net_mode: host, tproxy or null; null when any mode will do. */
    public final String netMode;
    /** The Root switch: TRUE on, FALSE off, null either. */
    public final Boolean root;
    /** A boot whose end DeviceChecker recorded after the guided run began. */
    public final boolean freshBoot;

    public Needs(String netMode, Boolean root, boolean freshBoot) {
        this.netMode = netMode;
        this.root = root;
        this.freshBoot = freshBoot;
    }
}

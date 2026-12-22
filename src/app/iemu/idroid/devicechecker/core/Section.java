// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.core;

import app.iemu.idroid.devicechecker.R;

/** The groups of the check list, in the order the list shows them. */
public enum Section {
    /** What a device test needs a person for, in the guided run's order. */
    BUILD(R.string.section_build, "Needs a person"),
    SYSTEM(R.string.section_system, "System & performance"),
    GRAPHICS(R.string.section_graphics, "Graphics & media"),
    AUDIO(R.string.section_audio, "Audio & sensors"),
    IOS(R.string.section_ios, "iOS integration"),
    NETWORK(R.string.section_network, "Network & background");

    /** The heading on screen, in the person's language. */
    public final int title;
    /** The heading in the report, which stays English. */
    public final String report;

    Section(int title, String report) {
        this.title = title;
        this.report = report;
    }
}

/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

/** AGPL edition bridge to DUKIntegrator's Swing/CLI window (general.Main). */
final class DukGui {

    private DukGui() {
    }

    static boolean available() {
        return true;
    }

    static void runCli(String[] args) throws Exception {
        general.Main.main(args);
    }

    static void initHidden() throws Exception {
        general.Main.main(new String[0]);
    }

    static void openWindow() {
        general.Main.openWindow();
    }

    static String installedConfigPath() {
        return general.Main._configPath;
    }
}

/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

/** Commercial edition stub: ANAF's AGPL DUKIntegrator GUI is not included. */
final class DukGui {

    private DukGui() {
    }

    static boolean available() {
        return false;
    }

    static void runCli(String[] args) {
        System.err.println("easyforme.app: interfata grafica DUKIntegrator (AGPL) nu este inclusa in editia comerciala");
        System.exit(2);
    }

    static void initHidden() {
    }

    static void openWindow() {
    }

    static String installedConfigPath() {
        return null;
    }
}

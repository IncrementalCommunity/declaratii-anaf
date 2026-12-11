/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.common;

import java.io.File;

/**
 * Per-user data and cache directories for easyforme.app (migrating older "easyforme.ro", "DUKIntegrator", and
 * "declaratii-anaf" directories once on first access).
 */
public final class AppDirs {

    public static final boolean INSTALLED = Boolean.getBoolean("duk.installed");

    /** The folder's name (older "easyforme.ro" / "DUKIntegrator" folders are migrated once). */
    public static final String NAME = "easyforme.app";

    private static volatile File dir;
    private static volatile File cache;

    private AppDirs() {
    }

    private static File base() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String home = System.getProperty("user.home");
        if (os.contains("win") && System.getenv("LOCALAPPDATA") != null) return new File(System.getenv("LOCALAPPDATA"));
        if (os.contains("mac")) return new File(home, "Library/Application Support");
        String xdg = System.getenv("XDG_DATA_HOME");
        return new File(xdg != null && !xdg.isEmpty() ? xdg : home + "/.local/share");
    }

    public static File dir() {
        File d = dir;
        if (d == null) {
            synchronized (AppDirs.class) {
                if ((d = dir) == null) {
                    d = new File(base(), NAME);
                    for (String legacy : new String[]{"easyforme.ro", "DUKIntegrator"}) {
                        if (d.exists()) break;
                        File old = new File(base(), legacy);
                        if (old.isDirectory() && !old.renameTo(d)) d = old;   // could not be renamed (in use): the old one goes on
                    }
                    dir = d;
                }
            }
        }
        return d;
    }

    /**
     * Where files fetched from ANAF are kept, shared by the window and the service: ~/Library/Caches/easyforme.app
     * (macOS), %LOCALAPPDATA%\easyforme.app-cache (Windows), $XDG_CACHE_HOME or ~/.cache/easyforme.app (Linux).
     * Older "easyforme.ro" / "declaratii-anaf" folders are migrated once.
     */
    public static File cacheDir() {
        File c = cache;
        if (c == null) {
            synchronized (AppDirs.class) {
                if ((c = cache) == null) {
                    String os = System.getProperty("os.name", "").toLowerCase();
                    String home = System.getProperty("user.home");
                    File parent;
                    String name = NAME;
                    boolean win = os.contains("win") && System.getenv("LOCALAPPDATA") != null;
                    if (win) {
                        parent = new File(System.getenv("LOCALAPPDATA"));
                        name = NAME + "-cache";   // the data folder has the plain name there
                    } else if (os.contains("mac")) parent = new File(home, "Library/Caches");
                    else {
                        String xdg = System.getenv("XDG_CACHE_HOME");
                        parent = new File(xdg != null && !xdg.isEmpty() ? xdg : home + "/.cache");
                    }
                    c = new File(parent, name);
                    String[] legacyCaches = win
                            ? new String[]{"easyforme.ro-cache", "declaratii-anaf"}
                            : new String[]{"easyforme.ro", "declaratii-anaf"};
                    for (String legacy : legacyCaches) {
                        if (c.exists()) break;
                        File old = new File(parent, legacy);
                        if (old.isDirectory() && !old.renameTo(c)) c = old;
                    }
                    cache = c;
                }
            }
        }
        return c;
    }
}

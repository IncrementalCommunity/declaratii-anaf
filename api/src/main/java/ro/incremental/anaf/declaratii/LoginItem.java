/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * "Start at login" for the installed app (jpackage sets jpackage.app-path): a LaunchAgent on macOS, a Run entry in
 * the user's registry on Windows, an autostart .desktop file on Linux. Only for the person's own account; nothing
 * is started now, the app simply opens at the next login.
 */
final class LoginItem {

    private static final String LABEL = "ro.easyforme.app";

    private LoginItem() {
    }

    /** The installed app's launcher, or null when running from a build (nothing sensible to start at login). */
    static String app() {
        String p = System.getProperty("jpackage.app-path");
        return p != null && new File(p).exists() ? p : null;
    }

    /** The app was called ANAF Interactive until 1.8: a login item made then is moved to this app. */
    static void migrate() {
        try {
            File old = new File(System.getProperty("user.home"), "Library/LaunchAgents/ro.incremental.anafinteractive.plist");
            if (old.isFile() && supported()) {
                Files.delete(old.toPath());
                set(true);
            }
            // the app was renamed or moved since the login item was made: it is written again for where the app is now
            File mine = plist();
            if (supported() && mine.isFile() && !Files.readString(mine.toPath()).contains(xml(app()))) set(true);
        } catch (Exception ignored) {
        }
    }

    static boolean supported() {
        return app() != null;
    }

    static boolean enabled() {
        String os = os();
        if (os.equals("mac")) return plist().isFile();
        if (os.equals("linux")) return desktop().isFile();
        try {
            Process p = new ProcessBuilder("reg", "query", RUN_KEY, "/v", "easyforme.app").redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    static void set(boolean on) throws IOException {
        String app = app();
        if (app == null) throw new IOException("Pornirea la autentificare merge doar pentru aplicatia instalata");
        switch (os()) {
            case "mac" -> {
                if (!on) {
                    Files.deleteIfExists(plist().toPath());
                    return;
                }
                plist().getParentFile().mkdirs();
                Files.writeString(plist().toPath(), """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                        <plist version="1.0">
                        <dict>
                            <key>Label</key><string>%s</string>
                            <key>ProgramArguments</key><array><string>%s</string></array>
                            <key>RunAtLoad</key><true/>
                            <key>ProcessType</key><string>Interactive</string>
                        </dict>
                        </plist>
                        """.formatted(LABEL, xml(app)), StandardCharsets.UTF_8);
            }
            case "linux" -> {
                if (!on) {
                    Files.deleteIfExists(desktop().toPath());
                    return;
                }
                desktop().getParentFile().mkdirs();
                Files.writeString(desktop().toPath(), "[Desktop Entry]\nType=Application\nName=easyforme.app\nExec=\"" + app + "\"\nX-GNOME-Autostart-enabled=true\n", StandardCharsets.UTF_8);
            }
            default -> run(on ? new String[]{"reg", "add", RUN_KEY, "/v", "easyforme.app", "/t", "REG_SZ", "/d", "\"" + app + "\"", "/f"}
                    : new String[]{"reg", "delete", RUN_KEY, "/v", "easyforme.app", "/f"});
        }
    }

    private static final String RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";

    private static void run(String[] cmd) throws IOException {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) throw new IOException(out.trim());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static String os() {
        String n = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        return n.contains("mac") ? "mac" : n.contains("win") ? "windows" : "linux";
    }

    private static File plist() {
        return new File(System.getProperty("user.home"), "Library/LaunchAgents/" + LABEL + ".plist");
    }

    private static File desktop() {
        String cfg = System.getenv("XDG_CONFIG_HOME");
        return new File(cfg != null && !cfg.isBlank() ? cfg : System.getProperty("user.home") + "/.config", "autostart/easyforme.app.desktop");
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}

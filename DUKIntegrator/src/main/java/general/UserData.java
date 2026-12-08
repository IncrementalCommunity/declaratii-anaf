package general;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * An installed application (the .app, .exe or .deb, started with -Dduk.installed=true) lives in a folder the user
 * cannot write to, while DUKIntegrator writes beside itself: versiuniCurente.txt and the card settings in config/,
 * each declaration's validator and PDF creator in lib/. Installed, both live in the user's folder instead:
 * ~/Library/Application Support/easyforme.ro (macOS), %LOCALAPPDATA%\easyforme.ro (Windows),
 * $XDG_DATA_HOME or ~/.local/share/easyforme.ro (Linux). The config shipped with the application is copied there
 * on first start; the list of declarations (formulare.txt) is refreshed whenever the application brings a new one.
 */
public final class UserData {

    public static final boolean INSTALLED = Boolean.getBoolean("duk.installed");

    private UserData() {
    }

    /** The folder's name; "DUKIntegrator" until the application became easyforme.ro (an older folder is renamed once). */
    public static final String NAME = "easyforme.ro";

    private static File base() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String home = System.getProperty("user.home");
        if (os.contains("win") && System.getenv("LOCALAPPDATA") != null) return new File(System.getenv("LOCALAPPDATA"));
        if (os.contains("mac")) return new File(home, "Library/Application Support");
        String xdg = System.getenv("XDG_DATA_HOME");
        return new File(xdg != null && !xdg.isEmpty() ? xdg : home + "/.local/share");
    }

    private static volatile File dir;

    public static File dir() {
        File d = dir;
        if (d == null) {
            synchronized (UserData.class) {
                if ((d = dir) == null) {
                    d = new File(base(), NAME);
                    File old = new File(base(), "DUKIntegrator");
                    if (!d.exists() && old.isDirectory() && !old.renameTo(d)) d = old;   // could not be renamed (in use): the old one goes on
                    dir = d;
                }
            }
        }
        return d;
    }

    private static volatile File cache;

    /**
     * Where files fetched from ANAF are kept, shared by the window and the service: ~/Library/Caches/easyforme.ro
     * (macOS), %LOCALAPPDATA%\easyforme.ro-cache (Windows), $XDG_CACHE_HOME or ~/.cache/easyforme.ro (Linux). The
     * older "declaratii-anaf" folder is renamed once.
     */
    public static File cacheDir() {
        File c = cache;
        if (c == null) {
            synchronized (UserData.class) {
                if ((c = cache) == null) {
                    String os = System.getProperty("os.name", "").toLowerCase();
                    String home = System.getProperty("user.home");
                    File parent;
                    String name = NAME;
                    if (os.contains("win") && System.getenv("LOCALAPPDATA") != null) {
                        parent = new File(System.getenv("LOCALAPPDATA"));
                        name = NAME + "-cache";   // the data folder has the plain name there
                    } else if (os.contains("mac")) parent = new File(home, "Library/Caches");
                    else {
                        String xdg = System.getenv("XDG_CACHE_HOME");
                        parent = new File(xdg != null && !xdg.isEmpty() ? xdg : home + "/.cache");
                    }
                    c = new File(parent, name);
                    File old = new File(parent, "declaratii-anaf");
                    if (!c.exists() && old.isDirectory() && !old.renameTo(c)) c = old;
                    cache = c;
                }
            }
        }
        return c;
    }

    /** Sets Main's config, lib and root folders to the user's folder, when installed and no -c was given. */
    public static void prepare() {
        if (!INSTALLED || (Main._configPath != null && !Main._configPath.isEmpty())) return;
        try {
            File jar = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File bundled = new File(jar.getParentFile(), "config");
            File data = dir();
            File config = new File(data, "config");
            File lib = new File(data, "lib");
            if (!config.isDirectory() && !config.mkdirs()) throw new IOException("Nu pot crea " + config);
            if (!lib.isDirectory() && !lib.mkdirs()) throw new IOException("Nu pot crea " + lib);
            File[] files = bundled.listFiles(File::isFile);
            if (files != null) for (File f : files) {
                File target = new File(config, f.getName());
                boolean list = f.getName().equals(LazyForms.LIST);
                if (target.isFile() && !(list && !Arrays.equals(Files.readAllBytes(f.toPath()), Files.readAllBytes(target.toPath())))) continue;
                Files.copy(f.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                // a new list of declarations: the versions file is written again from it
                if (list) Files.deleteIfExists(new File(config, Main._CURRENT_VERSIONS).toPath());
            }
            Main._configPath = Main.padPath(config.getAbsolutePath());
            Main._libPath = Main.padPath(lib.getAbsolutePath());
            Main._rootPath = Main.padPath(data.getAbsolutePath());
        } catch (Exception e) {
            System.err.println("DUKIntegrator: folderul utilizatorului nu poate fi pregatit: " + e.getMessage());
        }
    }

    /**
     * ANAF's Validator and PdfSuperCreator look for a declaration's jars beside their own jar; installed, that folder
     * is read-only, so they are pointed at the user's lib/ (where LazyForms puts the jars). Call after creating them.
     */
    public static void redirectAnaf() {
        if (!INSTALLED || Main._libPath == null) return;
        set("validator.Validator", "_libPath", Main._libPath);
        set("validator.Validator", "_rootPath", Main._libPath);
        set("pdf.PdfSuperCreator", "_libPath", Main._libPath);
    }

    static void set(String cls, String field, String value) {
        try {
            Field f = Class.forName(cls).getDeclaredField(field);
            f.setAccessible(true);
            f.set(null, value);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println("DUKIntegrator: " + cls + "." + field + ": " + e);
        }
    }
}

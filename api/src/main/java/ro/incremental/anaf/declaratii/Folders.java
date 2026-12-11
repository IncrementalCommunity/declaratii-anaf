/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The app's three folders, handled alike: the watched folder, the SPV archive and the documents the assistant creates.
 * Each one is, by default, a folder of its own in the user's easyforme.app folder (%LOCALAPPDATA%\easyforme.app on
 * Windows, ~/Library/Application Support/easyforme.app on macOS, ~/.local/share/easyforme.app on Linux). The person may
 * put any of them elsewhere, and what it holds moves with it. An environment variable (ANAF_ARCHIVE, ANAF_OUTPUT) fixes
 * a folder, and the app then leaves it where it is.
 *
 * The choices are kept in foldere.properties beside the other settings and read again whenever that file changes, so
 * the MCP process an assistant starts sees what the tray app chose. The first start of a version with this class keeps
 * the folders where they were: a watched folder chosen before, and easyforme.ro in Documents where the assistant used
 * to write, are recorded as the person's own choices.
 */
final class Folders {

    enum Kind {
        WATCHED("monitorizat", "Folder monitorizat", null),
        ARCHIVE("arhiva", "Arhiva SPV", "ANAF_ARCHIVE"),
        DOCUMENTS("documente", "Documente generate de asistent", "ANAF_OUTPUT");

        /** The name in foldere.properties, in the web address and of the default folder. */
        final String key;
        final String label;
        final String env;

        Kind(String key, String label, String env) {
            this.key = key;
            this.label = label;
            this.env = env;
        }

        /** The folder made for it inside a folder the person chose that already holds other things. */
        String subfolder() {
            return "easyforme.app " + key;
        }

        static Kind of(String key) {
            for (Kind k : values()) if (k.key.equals(key)) return k;
            return null;
        }
    }

    /** Tests use their own folders. */
    static volatile File home;
    static volatile List<Path> oldDocuments;

    private static final Properties settings = new Properties();
    private static long loadedAt = Long.MIN_VALUE;
    private static File loadedFrom;
    private static final List<Consumer<Kind>> listeners = new CopyOnWriteArrayList<>();

    private Folders() {
    }

    private static File home() {
        File h = home;
        return h != null ? h : ro.incremental.anaf.common.AppDirs.dir();
    }

    static File settingsFile() {
        return new File(home(), "foldere.properties");
    }

    static Path defaultPath(Kind k) {
        return home().toPath().resolve(k.key).toAbsolutePath().normalize();
    }

    /** The variable's value when one fixes the folder, else null. */
    static String env(Kind k) {
        if (k.env == null) return null;
        String v = System.getenv(k.env);
        return v == null || v.isBlank() ? null : v.trim();
    }

    static synchronized Path path(Kind k) {
        String env = env(k);
        if (env != null) return Path.of(env).toAbsolutePath().normalize();
        load();
        String v = settings.getProperty(k.key);
        return v == null || v.isBlank() ? defaultPath(k) : Path.of(v).toAbsolutePath().normalize();
    }

    /** The person chose another place for it. */
    static boolean custom(Kind k) {
        return env(k) == null && !path(k).equals(defaultPath(k));
    }

    /** Called after a folder moved (from any thread). */
    static void listen(Consumer<Kind> listener) {
        listeners.add(listener);
    }

    // ------------------------------------------------------------- moving

    /**
     * Where the folder goes when the person chooses "chosen": that folder itself when it is empty or new, else a folder
     * of its own inside it ("easyforme.ro arhiva"), so the archive is not spread among the person's other files.
     */
    static Path target(Kind k, Path chosen) throws IOException {
        Path c = chosen.toAbsolutePath().normalize();
        if (c.equals(path(k)) || !Files.isDirectory(c) || empty(c)) return c;
        Path sub = c.resolve(k.subfolder());
        if (!sub.equals(path(k)) && Files.isDirectory(sub) && !empty(sub)) {
            throw new IOException("In " + c + " exista deja folderul \"" + k.subfolder() + "\" si nu este gol; alegeti alt loc");
        }
        return sub;
    }

    /** Moves the folder, and everything in it, to the place target() gives for "chosen"; says what happened. */
    static String move(Kind k, Path chosen) throws IOException {
        return moveTo(k, target(k, chosen));
    }

    /** Back to its default place. */
    static String reset(Kind k) throws IOException {
        Path to = defaultPath(k);
        if (!to.equals(path(k)) && Files.isDirectory(to) && !empty(to)) {
            throw new IOException("Locatia implicita " + to + " nu este goala; mutati sau stergeti ce este in ea, apoi incercati din nou");
        }
        return moveTo(k, to);
    }

    static synchronized String moveTo(Kind k, Path to) throws IOException {
        if (env(k) != null) throw new IOException(k.label + " este stabilit prin variabila " + k.env + "; aplicatia nu il muta");
        Path from = path(k);
        to = to.toAbsolutePath().normalize();
        if (to.equals(from)) return k.label + " ramane in " + from;
        if (to.startsWith(from)) throw new IOException("Noua locatie nu poate fi in interiorul folderului actual (" + from + ")");
        if (from.startsWith(to)) throw new IOException("Noua locatie nu poate cuprinde folderul actual (" + from + ")");
        for (Kind o : Kind.values()) {
            if (o == k) continue;
            Path p = path(o);
            if (to.startsWith(p) || p.startsWith(to)) {
                throw new IOException("Noua locatie s-ar suprapune cu " + o.label.toLowerCase(java.util.Locale.ROOT) + " (" + p + "); alegeti un folder separat");
            }
        }
        boolean held = k != Kind.ARCHIVE || SpvSync.hold();
        if (!held) throw new IOException("Sincronizarea SPV ruleaza acum; mutati arhiva dupa ce se termina");
        List<String> left;
        try {
            left = Files.isDirectory(from) ? moveContents(from, to) : List.of();
            Files.createDirectories(to);
            record(k, to);
            if (k == Kind.ARCHIVE) Archive.reset();
        } finally {
            if (k == Kind.ARCHIVE) SpvSync.release();
        }
        if (left.isEmpty()) deleteIfEmpty(from);
        for (Consumer<Kind> l : listeners) {
            try {
                l.accept(k);
            } catch (RuntimeException e) {
                System.err.println("foldere: " + e);
            }
        }
        return left.isEmpty() ? k.label + " este acum in " + to
                : k.label + " este acum in " + to + ", dar acestea au ramas in " + from + " (folosite de alt program?): " + String.join("; ", left);
    }

    /** Moves what "from" holds into "to" (empty or new); what cannot be moved is listed. */
    private static List<String> moveContents(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        List<String> left = new ArrayList<>();
        List<Path> children = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(from)) {
            ds.forEach(children::add);
        }
        for (Path c : children) {
            try {
                moveTree(c, to.resolve(c.getFileName().toString()));
            } catch (IOException e) {
                left.add(c.getFileName() + " (" + e.getMessage() + ")");
            }
        }
        return left;
    }

    /** A rename on the same drive; across drives a copy, then the original deleted. */
    static void moveTree(Path from, Path to) throws IOException {
        try {
            Files.move(from, to);
            return;
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw e;
        } catch (IOException e) {
            // another drive, or a folder that cannot be renamed there: copy, then delete
        }
        try (java.util.stream.Stream<Path> all = Files.walk(from)) {
            for (Path p : (Iterable<Path>) all::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        deleteTree(from);
        if (Files.exists(from)) throw new IOException("copiat, dar originalul nu a putut fi sters");
    }

    static void deleteTree(Path root) {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> all = Files.walk(root)) {
            all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // in use: what is left stays
                }
            });
        } catch (IOException ignored) {
            // gone already
        }
    }

    private static void deleteIfEmpty(Path dir) {
        try {
            if (Files.isDirectory(dir) && empty(dir)) Files.delete(dir);
        } catch (IOException ignored) {
            // in use, or not ours to delete
        }
    }

    private static boolean empty(Path dir) throws IOException {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            return !ds.iterator().hasNext();
        }
    }

    // ------------------------------------------------------------- settings

    private static void record(Kind k, Path to) throws IOException {
        load();
        if (to.equals(defaultPath(k))) settings.remove(k.key);
        else settings.setProperty(k.key, to.toString());
        save();
    }

    private static void load() {
        File f = settingsFile();
        if (!f.equals(loadedFrom)) {
            loadedFrom = f;
            loadedAt = Long.MIN_VALUE;
        }
        if (!f.isFile()) adoptOldLocations();
        long m = f.lastModified();
        if (m == loadedAt) return;
        settings.clear();
        try (InputStream in = Files.newInputStream(f.toPath())) {
            settings.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // the defaults
        }
        loadedAt = m;
    }

    private static void save() throws IOException {
        File f = settingsFile();
        Files.createDirectories(f.getParentFile().toPath());
        try (OutputStream out = Files.newOutputStream(f.toPath())) {
            settings.store(new java.io.OutputStreamWriter(out, java.nio.charset.StandardCharsets.UTF_8),
                    "easyforme.app: locatiile folderelor (lipsa = locatia implicita)");
        }
        loadedAt = f.lastModified();
    }

    /** Once: the folders an older version used stay where they are, recorded as the person's choices. */
    private static void adoptOldLocations() {
        settings.clear();
        File watched = new File(home(), "monitorizare.properties");
        if (watched.isFile()) {
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(watched.toPath())) {
                p.load(in);
                String folder = p.getProperty("folder");
                if (folder != null && !folder.isBlank()) settings.setProperty(Kind.WATCHED.key, Path.of(folder).toAbsolutePath().normalize().toString());
            } catch (IOException | RuntimeException ignored) {
                // none chosen
            }
        }
        for (Path old : oldDocuments()) {
            if (Files.isDirectory(old)) {
                settings.setProperty(Kind.DOCUMENTS.key, old.toAbsolutePath().normalize().toString());
                break;
            }
        }
        try {
            save();
        } catch (IOException e) {
            System.err.println("foldere.properties: " + e.getMessage());
        }
    }

    /** Where the assistant used to write: easyforme.ro in Documents (as Explorer shows it, then ~/Documents), or DUKIntegrator. */
    private static List<Path> oldDocuments() {
        List<Path> given = oldDocuments;
        if (given != null) return given;
        Path docs = McpServer.documentsDir();
        Path home = Path.of(System.getProperty("user.home"), "Documents");
        Set<Path> olds = new LinkedHashSet<>(List.of(docs.resolve("easyforme.ro"), home.resolve("easyforme.ro"),
                docs.resolve("DUKIntegrator"), home.resolve("DUKIntegrator")));
        return new ArrayList<>(olds);
    }
}

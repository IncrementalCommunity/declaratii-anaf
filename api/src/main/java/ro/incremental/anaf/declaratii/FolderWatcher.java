/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The desktop application's watched folder: every few seconds it looks through the folder and its subfolders for
 * declarations (name.xml, with name.zip beside it attached to the PDF, e.g. test1_168.xml and test1_168.zip) and
 * leaves beside each one, as the batch mode does:
 *   name.pdf, or name-semnat.pdf when automatic signing is on (a card and its PIN given in the tray)
 *   name.ok.txt   the PDF was created (with the validator's report)
 *   name.err.txt  the declaration was refused, or signing failed (the reason)
 * name.ok.txt or name.err.txt mark a declaration as done: delete either one and it is processed again. A file is taken
 * only once it has stopped changing, so a copy in progress is not read half-written.
 *
 * The folder is where Folders says ("monitorizat" in the user's easyforme.ro folder unless the person moved it).
 * Settings (on/off, card) are kept in monitorizare.properties in the user's easyforme.ro folder; the PIN
 * is kept in memory, or read from ANAF_PIN, ANAF_PIN_FILE or a file "pin" in the user's easyforme.ro folder (chmod 600).
 */
final class FolderWatcher {

    private static final long SCAN_SECONDS = 5;
    private final long quietMillis;

    private final File settingsFile;
    private final Properties settings = new Properties();
    private final Map<Path, Long> seen = new HashMap<>();   // file -> size at the previous scan
    private final Consumer<String> notify;
    private ScheduledExecutorService timer;
    private volatile String pin;

    /** The app's watched folder, where Folders says (and the person may move it). */
    private final boolean shared;

    FolderWatcher(Consumer<String> notify) {
        this(new File(ro.incremental.anaf.common.AppDirs.dir(), "monitorizare.properties"), 3000, notify, true);
    }

    /** settingsFile and the quiet time a file must not change for, the folder set with setFolder: tests use their own. */
    FolderWatcher(File settingsFile, long quietMillis, Consumer<String> notify) {
        this(settingsFile, quietMillis, notify, false);
    }

    private FolderWatcher(File settingsFile, long quietMillis, Consumer<String> notify, boolean shared) {
        this.shared = shared;
        this.notify = notify;
        this.quietMillis = quietMillis;
        this.settingsFile = settingsFile;
        if (settingsFile.isFile()) {
            try (InputStream in = Files.newInputStream(settingsFile.toPath())) {
                settings.load(in);
            } catch (IOException ignored) {
                // start with no settings
            }
        }
        this.pin = envPin();
    }

    // ------------------------------------------------------------- settings

    File folder() {
        if (shared) return Folders.path(Folders.Kind.WATCHED).toFile();
        String f = settings.getProperty("folder");
        return f == null || f.isBlank() ? null : new File(f);
    }

    boolean active() {
        return "true".equals(settings.getProperty("active")) && folder() != null;
    }

    String card() {
        String c = settings.getProperty("card");
        return c == null || c.isBlank() ? null : c;
    }

    String certificate() {
        String c = settings.getProperty("certificate");
        return c == null || c.isBlank() ? null : c;
    }

    boolean signing() {
        if (suspendedAt != 0) {
            // stopped after a failed signing: until signing is set again, or the pin file changes
            if (pinFileTime() == suspendedAt) return false;
            suspendedAt = 0;
            pin = envPin();
        }
        if (pin == null) pin = envPin();   // a pin file written while the app runs
        return card() != null && pin != null && !pin.isEmpty();
    }

    /** Signing failed (wrong PIN, card missing): no more attempts until it is set again, so the card is not locked. */
    private volatile long suspendedAt;

    private static long pinFileTime() {
        String f = System.getenv("ANAF_PIN_FILE");
        File file = f != null && !f.isEmpty() ? new File(f) : new File(ro.incremental.anaf.common.AppDirs.dir(), "pin");
        return file.isFile() ? Math.max(1, file.lastModified()) : 1;
    }

    /** Tests only: the app's own folder is moved with Folders. */
    void setFolder(File folder) {
        settings.setProperty("folder", folder.getAbsolutePath());
        save();
    }

    void setActive(boolean on) {
        settings.setProperty("active", String.valueOf(on));
        save();
        if (on) start();
        else stop();
    }

    /** Automatic signing with this card (the .cfg name) and PIN; the PIN is kept in memory only. */
    void setSigning(String card, String certificate, String pin) {
        if (card == null) settings.remove("card");
        else settings.setProperty("card", card);
        if (certificate == null || certificate.isBlank()) settings.remove("certificate");
        else settings.setProperty("certificate", certificate);
        this.pin = pin;
        this.suspendedAt = 0;
        save();
    }

    void stopSigning() {
        this.pin = null;
        settings.remove("card");
        save();
    }

    private void save() {
        try {
            Files.createDirectories(settingsFile.getParentFile().toPath());
            try (OutputStream out = Files.newOutputStream(settingsFile.toPath())) {
                settings.store(out, "DUKIntegrator: folderul monitorizat (PIN-ul nu se salveaza)");
            }
        } catch (IOException e) {
            notify.accept("Setarile monitorizarii nu pot fi salvate: " + e.getMessage());
        }
    }

    /** The PIN from ANAF_PIN, else the file ANAF_PIN_FILE names, else the file "pin" in the user's easyforme.ro folder. */
    static String envPin() {
        String p = System.getenv("ANAF_PIN");
        String f = System.getenv("ANAF_PIN_FILE");
        if ((f == null || f.isEmpty()) && new File(ro.incremental.anaf.common.AppDirs.dir(), "pin").isFile()) f = new File(ro.incremental.anaf.common.AppDirs.dir(), "pin").getPath();
        if ((p == null || p.isEmpty()) && f != null && !f.isEmpty()) {
            try {
                p = Files.readString(Path.of(f)).trim();
            } catch (IOException e) {
                p = null;
            }
        }
        return p == null || p.isEmpty() ? null : p;
    }

    // ------------------------------------------------------------- scanning

    synchronized void start() {
        if (timer != null || !active()) return;
        try {
            Files.createDirectories(folder().toPath());
        } catch (IOException e) {
            notify.accept("Folderul monitorizat nu poate fi creat: " + e.getMessage());
        }
        timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "folder-monitorizat");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(this::scanSafely, 1, SCAN_SECONDS, TimeUnit.SECONDS);
    }

    synchronized void stop() {
        if (timer != null) timer.shutdownNow();
        timer = null;
    }

    private void scanSafely() {
        try {
            scan();
        } catch (Throwable t) {
            System.err.println("folder monitorizat: " + t);
        }
    }

    /** One pass: every declaration without its .ok.txt or .err.txt that has stopped changing. */
    void scan() throws IOException {
        File root = folder();
        if (root == null || !root.isDirectory()) return;
        List<Path> xmls = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root.toPath())) {
            s.filter(Files::isRegularFile).filter(p -> {
                String n = p.getFileName().toString();
                return n.toLowerCase(Locale.ROOT).endsWith(".xml") && !n.startsWith(".") && !hidden(root.toPath(), p);
            }).sorted().forEach(xmls::add);
        }
        int done = 0, failed = 0;
        StringBuilder names = new StringBuilder();
        for (Path xml : xmls) {
            String base = xml.getFileName().toString().replaceAll("(?i)\\.xml$", "");
            Path dir = xml.getParent();
            Path ok = dir.resolve(base + ".ok.txt"), err = dir.resolve(base + ".err.txt");
            if (Files.exists(ok) || Files.exists(err)) {
                seen.remove(xml);
                continue;
            }
            Path zip = sibling(dir, base + ".zip");
            boolean xmlReady = settled(xml), zipReady = zip == null || settled(zip);   // both noted on every pass
            if (!xmlReady || !zipReady) continue;
            seen.remove(xml);
            if (zip != null) seen.remove(zip);

            boolean sign = signing();
            String card = sign ? card() : null;
            Path pdf = dir.resolve(base + (sign ? "-semnat.pdf" : ".pdf"));
            String outcome;
            try {
                outcome = Batch.one(xml, null, null, card, sign ? pin : null, certificate(), false, pdf, err,
                        dir.resolve(base + ".wrn.txt"), ok, true);
            } catch (Exception e) {
                Files.writeString(err, "Fisier: " + xml + "\nCod: -9\n" + e.getClass().getSimpleName() + ": " + e.getMessage() + "\n", StandardCharsets.UTF_8);
                outcome = "refused";
            }
            if (Files.exists(err)) {
                Files.writeString(err, "\nStergeti acest fisier ca declaratia sa fie prelucrata din nou.\n", StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.APPEND);
            }
            if (outcome.equals("card")) {
                // a wrong PIN tried on every file would lock the card: stop signing until it is set again
                this.pin = null;
                this.suspendedAt = pinFileTime();
                notify.accept("Semnarea automata s-a oprit: " + base + ".err.txt spune de ce (PIN, card). Setati din nou semnarea din meniu.");
                failed++;
            } else if (outcome.equals("refused")) {
                failed++;
            } else {
                done++;
            }
            if (names.length() < 200) names.append(names.length() == 0 ? "" : ", ").append(xml.getFileName());
        }
        if (done + failed > 0) {
            notify.accept((done > 0 ? done + " PDF create" : "") + (done > 0 && failed > 0 ? ", " : "")
                    + (failed > 0 ? failed + " cu erori (.err.txt)" : "") + ": " + names);
        }
    }

    /** The file has the same size as at the previous scan and has not changed for a few seconds. */
    private boolean settled(Path p) throws IOException {
        long size = Files.size(p);
        Long before = seen.put(p, size);
        long age = System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis();
        return before != null && before == size && age >= quietMillis;
    }

    private static boolean hidden(Path root, Path p) {
        for (Path part : root.relativize(p)) if (part.toString().startsWith(".")) return true;
        return false;
    }

    private static Path sibling(Path dir, String name) {
        File[] here = dir.toFile().listFiles((d, n) -> n.equalsIgnoreCase(name));
        return here == null || here.length == 0 ? null : here[0].toPath();
    }
}

/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * One validation (and PDF) of one declaration.
 *
 * ANAF's validators and PDF creators work with file paths. When the version allows it (see FormRegistry.Loaded
 * #inMemory) those paths are in memory (memio): the XML, the error report and the PDF never reach the disk. Otherwise
 * each request gets its own private folder under the work folder (ANAF_WORKDIR, else the system temp folder).
 * Either way cleanup() drops everything; nothing is kept after the answer is sent.
 *
 * Created by Alex Proca <alex.proca@gmail.com> on 14/04/16.
 */
public class Result {
    public final String message;
    public final String decName;
    public final int resultCode;
    /** true when this request's files were only in memory */
    public final boolean inMemory;
    /** the PDF's path (in memory or on disk), or null when no PDF was made */
    public final String pdfPath;
    /** the request's folder (in memory or on disk), or null */
    public final String folder;

    static final int PERIOADA_RAPORTARE_ERONATA = -4;
    static final int FISIER_VALID = 0;
    static final int TIP_DECLARATIE_NECUNOSCUT = -8;

    public static final int UNKNOWN_ERROR = -9;

    public Result(String message, int resultCode) {
        this(message, resultCode, "", false, null, null);
    }

    Result(String message, int resultCode, String decName, boolean inMemory, String pdfPath, String folder) {
        this.message = message;
        this.resultCode = resultCode;
        this.decName = decName;
        this.inMemory = inMemory;
        this.pdfPath = pdfPath;
        this.folder = folder;
    }

    public boolean hasPdf() {
        if (pdfPath == null) return false;
        return inMemory ? MemBridge.get(pdfPath) != null : new File(pdfPath).isFile();
    }

    public byte[] pdf() throws IOException {
        if (pdfPath == null) return null;
        return inMemory ? MemBridge.get(pdfPath) : Files.readAllBytes(Path.of(pdfPath));
    }

    /** Drops everything this request wrote, in memory or on disk. */
    public void cleanup() {
        if (folder == null) return;
        if (inMemory) {
            MemBridge.release(folder);
            return;
        }
        try (Stream<Path> files = Files.walk(Path.of(folder))) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // already gone
        }
    }

    /** The folder for per-request files on disk: ANAF_WORKDIR (for example a RAM disk or tmpfs), else the system temp folder. */
    static Path workDir() throws IOException {
        String env = System.getenv("ANAF_WORKDIR");
        Path dir = env == null || env.isBlank() ? Path.of(System.getProperty("java.io.tmpdir")) : Path.of(env.trim());
        Files.createDirectories(dir);
        return dir;
    }

    /** A new folder only this process can read, inside the work folder. */
    static File newFolder() throws IOException {
        try {
            return Files.createTempDirectory(workDir(), "anaf", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toFile();
        } catch (UnsupportedOperationException e) {
            return Files.createTempDirectory(workDir(), "anaf").toFile();
        }
    }

    public JsonObject toJsonObject() {
        JsonObject ret = new JsonObject();
        ret.put("message", message);
        ret.put("decName", decName);
        ret.put("resultCode", resultCode);
        return ret;
    }

    public String toJSON() {
        return toJsonObject().toString();
    }

    @Override
    public String toString() {
        return "Result{Message=" + message + ", DecName=" + decName + ", ResultCode=" + resultCode + ", inMemory=" + inMemory + "}";
    }

    /** With the current manifest's version of the form (d300). createPdf=false only validates. */
    public static Result current(String xml, String declName, boolean createPdf) {
        return ValidatorBackend.runCurrent(xml, declName, createPdf);
    }

    /**
     * One validation or PDF at a time: ANAF's validators and its shared DecValidation/DecPdf keep state in static
     * fields, which concurrent requests could mix up (reported by a fork of this project). Fair, so requests run in
     * the order they came; a request that waits longer than ANAF_LOCK_TIMEOUT seconds (default 120) is refused.
     */
    private static final java.util.concurrent.locks.ReentrantLock ANAF = new java.util.concurrent.locks.ReentrantLock(true);
    private static final long LOCK_TIMEOUT_SECONDS = longEnv("ANAF_LOCK_TIMEOUT", 120);

    private static long longEnv(String name, long fallback) {
        try {
            return Long.parseLong(System.getenv(name));
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Runs ANAF code (validation, PDF creation, DUKIntegrator's PDF check) under the one-at-a-time rule. */
    static <T> T withAnafLock(java.util.concurrent.Callable<T> work) throws Exception {
        if (!ANAF.tryLock(LOCK_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)) {
            throw new IllegalStateException("Serviciul este ocupat cu alte declaratii; reincercati in cateva minute");
        }
        try {
            return work.call();
        } finally {
            ANAF.unlock();
        }
    }
}

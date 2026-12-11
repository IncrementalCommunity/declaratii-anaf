/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/**
 * Writes patched copies of ANAF's shared jars (DecValidation, DecPdf, Validator): every class rewritten by
 * {@link Rewriter}, every other entry copied as is. The originals in the mirror are never changed.
 *
 *   java ro.incremental.anaf.memio.PatchJars <output folder> <jar>...
 *
 * Next to the jars it writes patched.txt: input and output sha256, rewritten classes and anything not covered.
 */
public final class PatchJars {

    private PatchJars() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        StringBuilder report = new StringBuilder();
        for (int i = 1; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            Path target = out.resolve(jar.getFileName());
            List<String> rewritten = new ArrayList<>();
            Set<String> unsupported = new TreeSet<>();
            try (ZipInputStream in = new ZipInputStream(Files.newInputStream(jar));
                 ZipOutputStream zout = new ZipOutputStream(Files.newOutputStream(target))) {
                ZipEntry e;
                while ((e = in.getNextEntry()) != null) {
                    byte[] bytes = in.readAllBytes();
                    if (e.getName().endsWith(".class")) {
                        Rewriter.Outcome o = Rewriter.rewrite(bytes);
                        unsupported.addAll(o.unsupported());
                        if (o.changed()) {
                            rewritten.add(e.getName());
                            bytes = o.bytes();
                        }
                    }
                    // signatures would no longer match the rewritten classes
                    if (e.getName().matches("(?i)META-INF/.*\\.(SF|RSA|DSA|EC)")) continue;
                    ZipEntry copy = new ZipEntry(e.getName());
                    copy.setTime(e.getTime());
                    zout.putNextEntry(copy);
                    zout.write(bytes);
                    zout.closeEntry();
                }
            }
            report.append(jar.getFileName()).append('\n')
                    .append("  from    ").append(jar).append("  sha256 ").append(sha256(jar)).append('\n')
                    .append("  patched ").append(target).append("  sha256 ").append(sha256(target)).append('\n')
                    .append("  rewritten classes: ").append(rewritten).append('\n')
                    .append("  not covered: ").append(unsupported.isEmpty() ? "none" : unsupported).append('\n');
        }
        Files.writeString(out.resolve("patched.txt"), report.toString());
        System.out.print(report);
    }

    private static String sha256(Path p) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}

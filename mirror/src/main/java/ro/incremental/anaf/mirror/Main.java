/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.mirror;

import java.io.File;
import java.util.List;

/**
 * java -jar mirror.jar sync [repository folder] [--recheck]   mirror static.anaf.ro into lib/
 * java -jar mirror.jar verify [repository folder]              re-hash every mirrored file against lib/catalog.xml
 * java -jar mirror.jar import-history [repository folder]      keep the jars of the old flat lib/ folder in lib/history
 *
 * Gradle runs these as updateFromANAF (-PanafRecheck), verifyAnafMirror and importAnafHistory.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        List<String> a = List.of(args);
        if (a.isEmpty()) {
            System.err.println("usage: sync|verify|import-history [repository folder] [--recheck]");
            System.exit(2);
        }
        File root = a.stream().skip(1).filter(s -> !s.startsWith("--")).findFirst().map(File::new).orElse(new File("."))
                .getAbsoluteFile();
        AnafMirror mirror = new AnafMirror(root, a.contains("--recheck"));
        switch (a.get(0)) {
            case "sync" -> System.out.println(mirror.sync());
            case "import-history" -> System.out.println(mirror.importLegacy());
            case "verify" -> {
                int bad = mirror.verify();
                if (bad > 0) {
                    System.err.println(bad + " mirrored files do not match lib/catalog.xml");
                    System.exit(1);
                }
                System.out.println("ANAF mirror: " + mirror.entries.size() + " files match lib/catalog.xml");
            }
            default -> {
                System.err.println("unknown command: " + a.get(0));
                System.exit(2);
            }
        }
    }
}

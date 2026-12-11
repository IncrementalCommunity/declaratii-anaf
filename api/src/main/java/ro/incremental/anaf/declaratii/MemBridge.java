/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import ro.incremental.anaf.memio.MemIO;
import ro.incremental.anaf.memio.Rewriter;

import java.io.File;
import java.util.Set;

/** Bridge to :memio in-memory file system and bytecode rewriter. */
final class MemBridge {

    record RewriteOutcome(boolean changed, byte[] bytes, Set<String> unsupported) {
    }

    private MemBridge() {
    }

    static boolean available() {
        return true;
    }

    static boolean isMem(String path) {
        return MemIO.isMem(path);
    }

    static byte[] get(String path) {
        return MemIO.get(path);
    }

    static void put(String path, byte[] bytes) {
        MemIO.put(path, bytes);
    }

    static void release(String folder) {
        MemIO.release(folder);
    }

    static String newRoot() {
        return MemIO.newRoot();
    }

    static boolean isFile(File f) {
        return MemIO.file_isFile(f);
    }

    static int size() {
        return MemIO.size();
    }

    static RewriteOutcome rewrite(byte[] classBytes) {
        Rewriter.Outcome o = Rewriter.rewrite(classBytes);
        return new RewriteOutcome(o.changed(), o.bytes(), o.unsupported());
    }
}

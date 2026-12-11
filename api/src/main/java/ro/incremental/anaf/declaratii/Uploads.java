/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * An uploaded declaration may come inside a ZIP (an idea from a fork of this project): the XML for validation, PDF and
 * signing, the PDF for the PDF check and signing. A ZIP is recognised by its first bytes, whatever the file is called,
 * and must hold exactly one file of the kind asked for (folders and macOS __MACOSX entries are ignored). Anything that
 * is not a ZIP passes through unchanged. Unpacked size is capped like uploads (ANAF_MAX_UPLOAD_MB).
 */
final class Uploads {

    private Uploads() {
    }

    static InputStream xml(InputStream in) throws IOException {
        return unwrap(in, ".xml");
    }

    static InputStream pdf(InputStream in) throws IOException {
        return unwrap(in, ".pdf");
    }

    static InputStream unwrap(InputStream in, String extension) throws IOException {
        if (in == null) return null;
        byte[] bytes = in.readAllBytes();
        if (!isZip(bytes)) return new ByteArrayInputStream(bytes);
        List<String> names = new ArrayList<>();
        byte[] found = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            int entries = 0;
            while ((e = zip.getNextEntry()) != null) {
                if (++entries > 1000) throw new IOException("Arhiva ZIP are prea multe fisiere");
                String name = e.getName();
                String base = name.substring(name.lastIndexOf('/') + 1);
                if (e.isDirectory() || name.startsWith("__MACOSX/") || base.startsWith("._")) continue;
                if (!base.toLowerCase(Locale.ROOT).endsWith(extension)) continue;
                names.add(name);
                byte[] data = zip.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, Request.MAX_BYTES + 1));
                if (data.length > Request.MAX_BYTES) throw new Request.TooLarge();
                found = data;
            }
        }
        if (names.isEmpty()) throw new IOException("Arhiva ZIP nu contine niciun fisier " + extension);
        if (names.size() > 1) throw new IOException("Arhiva ZIP contine mai multe fisiere " + extension + ": " + names);
        return new ByteArrayInputStream(found);
    }

    static boolean isZip(byte[] b) {
        return b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
    }
}

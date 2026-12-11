/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Embedded file specification holding the attachment filename and raw bytes. */
public class PdfFileSpecification {

    private final String fileDisplay;
    private final byte[] bytes;

    private PdfFileSpecification(String fileDisplay, byte[] bytes) {
        this.fileDisplay = fileDisplay;
        this.bytes = bytes;
    }

    public static PdfFileSpecification fileEmbedded(PdfWriter writer, String filePath,
                                                      String fileDisplay, byte[] fileStore) throws IOException {
        byte[] data;
        if (fileStore != null) {
            data = fileStore;
        } else if (filePath != null && !filePath.isEmpty()) {
            Path p = Path.of(filePath);
            if (!Files.isRegularFile(p)) {
                throw new IOException(filePath + " not found as file or resource.");
            }
            data = Files.readAllBytes(p);
        } else {
            throw new IOException("Missing embedded file path and bytes.");
        }
        String display = fileDisplay != null && !fileDisplay.isEmpty()
                ? fileDisplay
                : new File(filePath).getName();
        return new PdfFileSpecification(display, data);
    }

    String getFileDisplay() {
        return fileDisplay;
    }

    byte[] getBytes() {
        return bytes;
    }
}

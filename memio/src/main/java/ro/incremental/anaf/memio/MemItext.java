/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import com.itextpdf.text.pdf.PdfFileSpecification;
import com.itextpdf.text.pdf.PdfWriter;

import java.io.IOException;

/**
 * iText calls that open a file by path, for rewritten ANAF code. ANAF's PDF creators attach the declaration's XML to
 * the PDF with fileEmbedded(writer, path, name, null), and iText then reads the path itself.
 */
public final class MemItext {

    private MemItext() {
    }

    public static PdfFileSpecification fileEmbedded(PdfWriter writer, String filePath, String fileDisplay, byte[] fileStore)
            throws IOException {
        if (fileStore == null && MemIO.isMem(filePath)) {
            fileStore = MemIO.get(filePath);
            if (fileStore == null) throw new IOException(filePath + " not found as file or resource.");
        }
        return PdfFileSpecification.fileEmbedded(writer, filePath, fileDisplay, fileStore);
    }
}
